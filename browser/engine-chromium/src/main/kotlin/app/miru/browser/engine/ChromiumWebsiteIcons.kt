// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Direct origin favicon fetcher supporting page-declared `<link rel="icon">` URLs,
 * an 8 MiB memory-only LRU bitmap cache for normal tabs, zero cookies/disk cache,
 * and strict private-tab isolation.
 */
internal class ChromiumWebsiteIcons : WebsiteIconLoader {
    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val pageIconUrls = LruCache<String, String>(512)
    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    suspend fun fetchPageIcon(
        pageUrl: String,
        declaredIconUrl: String?,
        isPrivate: Boolean,
    ): Bitmap? {
        val candidates = buildList {
            declaredIconUrl
                ?.trim()
                ?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
                ?.let(::add)
            faviconUrl(pageUrl)?.let(::add)
        }.distinct()
        for (iconUrl in candidates) {
            if (!isPrivate) {
                cache.get(iconUrl)?.let { cached ->
                    pageIconUrls.put(pageUrl, iconUrl)
                    return cached
                }
            }
            val decoded = fetchBitmap(iconUrl) ?: continue
            if (!isPrivate) {
                cache.put(iconUrl, decoded)
                pageIconUrls.put(pageUrl, iconUrl)
            }
            return decoded
        }
        return null
    }

    override suspend fun load(url: String): Bitmap? {
        val mapped = pageIconUrls.get(url)
        val iconUrl = mapped ?: faviconUrl(url) ?: return null
        cache.get(iconUrl)?.let { return it }
        return fetchBitmap(iconUrl)?.also { bmp ->
            cache.put(iconUrl, bmp)
        }
    }

    override fun clearMemory() {
        cache.evictAll()
        pageIconUrls.evictAll()
    }

    private suspend fun fetchBitmap(iconUrl: String): Bitmap? = withContext(Dispatchers.IO) {
        try {
            client.newCall(Request.Builder().url(iconUrl).build()).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val bytes = response.body?.bytes() ?: return@withContext null
                if (bytes.size > 1024 * 1024) return@withContext null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
}
