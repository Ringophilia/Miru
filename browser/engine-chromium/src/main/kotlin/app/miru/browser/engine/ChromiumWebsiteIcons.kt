// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.LruCache
import app.miru.common.previewSampleSize
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody

private const val MAX_ICON_BYTES = 1024L * 1024
private const val RETRY_AFTER_MS = 15_000L

/** Bound decoded HTTP bytes even when the server streams or compresses the response. */
internal fun ResponseBody.readIconBytes(): ByteArray? {
    if (contentLength() > MAX_ICON_BYTES) return null
    val source = source()
    if (source.request(MAX_ICON_BYTES + 1)) return null
    return source.readByteArray()
}

/** Ordinary tabs share a memory-only cache. Private lookups bypass all mappings and results. */
internal class ChromiumWebsiteIcons : WebsiteIconLoader {
    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val pageIconUrls = LruCache<String, String>(512)
    private val retryAfter = LruCache<String, Long>(128)
    private val locks = Array(64) { Mutex() }
    private val cacheLock = Any()
    private var generation = 0L
    private val client by lazy {
        OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply { maxRequests = 4; maxRequestsPerHost = 2 })
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    suspend fun fetchPageIcon(pageUrl: String, declaredIconUrl: String?, isPrivate: Boolean): Bitmap? {
        val version = synchronized(cacheLock) { generation }
        val declared = declaredIconUrl?.trim()?.toHttpUrlOrNull()
            ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
            ?.newBuilder()?.fragment(null)?.build()?.toString()
        for (url in listOfNotNull(declared, faviconUrl(pageUrl)).distinct()) {
            val bitmap = if (isPrivate) fetch(url) else shared(url, version)
            if (bitmap != null) {
                if (!isPrivate) synchronized(cacheLock) {
                    if (version == generation) pageIconUrls.put(pageUrl, url)
                }
                return bitmap
            }
        }
        return null
    }

    override suspend fun load(url: String): Bitmap? {
        val (version, mapped) = synchronized(cacheLock) { generation to pageIconUrls.get(url) }
        return shared(mapped ?: faviconUrl(url) ?: return null, version)
    }

    private suspend fun shared(url: String, version: Long): Bitmap? {
        // A bounded set of locks keeps simultaneous history rows for a site from
        // issuing the same request. Waiters cancel when a row scrolls offscreen.
        val lock = locks[url.hashCode() and (locks.size - 1)]
        return lock.withLock {
            synchronized(cacheLock) {
                if (version != generation) return null
                cache.get(url)?.let { return it }
                if ((retryAfter.get(url) ?: 0L) > SystemClock.elapsedRealtime()) return null
            }
            val result = fetch(url)
            synchronized(cacheLock) {
                if (version != generation) return null
                if (result == null) {
                    retryAfter.put(url, SystemClock.elapsedRealtime() + RETRY_AFTER_MS)
                } else {
                    retryAfter.remove(url)
                    cache.put(url, result)
                }
            }
            result
        }
    }

    override fun clearMemory() {
        synchronized(cacheLock) {
            generation++
            cache.evictAll()
            retryAfter.evictAll()
            pageIconUrls.evictAll()
        }
    }

    private suspend fun fetch(url: String): Bitmap? = withContext(Dispatchers.IO) {
        val request = runCatching { Request.Builder().url(url).build() }.getOrNull() ?: return@withContext null
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resume(null)

                override fun onResponse(call: Call, response: Response) {
                    val icon = try {
                        response.use {
                            if (!it.isSuccessful || !continuation.isActive) return@use null
                            val bytes = it.body.readIconBytes() ?: return@use null
                            if (continuation.isActive) decode(bytes) else null
                        }
                    } catch (_: Exception) {
                        null
                    }
                    continuation.resume(icon)
                }
            })
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = previewSampleSize(bounds.outWidth, bounds.outHeight, targetPx = 96)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}
