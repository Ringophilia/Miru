// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.downloads

import androidx.core.net.toUri
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.miru.common.previewSampleSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object DownloadThumbnailPolicy {
    fun supportsThumbnail(category: DownloadCategory, completed: Boolean, offline: Boolean, destUri: String?): Boolean =
        completed && !offline && !destUri.isNullOrBlank() &&
            (category == DownloadCategory.IMAGE || category == DownloadCategory.VIDEO)

    fun computeSampleSize(width: Int, height: Int, targetPx: Int) = previewSampleSize(width, height, targetPx)
}

private object DownloadThumbnailCache {
    private const val THUMB_PX = 96
    private val decoder = Dispatchers.IO.limitedParallelism(2)
    private val cache = LruCache<String, Bitmap>(32)

    fun clear() = cache.evictAll()

    suspend fun load(context: Context, item: DownloadItem): Bitmap? {
        val uriString = item.destUri ?: return null
        val key = "${item.id}:${item.completedAt}:$uriString"
        if (!item.isPrivate) cache.get(key)?.takeUnless { it.isRecycled }?.let { return it }
        return withContext(decoder) {
            val uri = uriString.toUri()
            val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { context.contentResolver.loadThumbnail(uri, Size(THUMB_PX, THUMB_PX), null) }.getOrNull()
            } else {
                null
            } ?: if (item.category == DownloadCategory.IMAGE) {
                decodeSampledImage(context, uri)
            } else {
                null
            }
            if (!item.isPrivate && decoded != null && !decoded.isRecycled && decoded.allocationByteCount <= 192 * 192 * 4) {
                cache.put(key, decoded)
            }
            decoded
        }
    }

    private fun decodeSampledImage(context: Context, uri: Uri): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = DownloadThumbnailPolicy.computeSampleSize(bounds.outWidth, bounds.outHeight, THUMB_PX)
        }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }.getOrNull()
}

fun clearDownloadThumbnails() = DownloadThumbnailCache.clear()

@Composable
internal fun DownloadLeadingThumb(
    row: UnifiedDownload,
    completed: Boolean,
    progress: Float,
    completion: Float,
    reducedMotion: Boolean,
) {
    val item = row.item
    val eligible = DownloadThumbnailPolicy.supportsThumbnail(item.category, completed, row.offline, item.destUri)
    val context = LocalContext.current
    var bitmap by remember(item.id, item.destUri, item.completedAt, eligible) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.id, item.destUri, item.completedAt, eligible) {
        if (eligible) bitmap = DownloadThumbnailCache.load(context, item)
    }
    val ready = bitmap?.takeUnless { it.isRecycled }
    if (ready != null) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(8.dp))
                .testTag("download-thumbnail-${item.id}"),
        ) {
            Image(
                bitmap = remember(ready) { ready.asImageBitmap() },
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            if (item.category == DownloadCategory.VIDEO) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(3.dp)
                        .size(16.dp)
                        .background(Color.Black.copy(alpha = 0.65f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
    } else {
        DownloadStatusIcon(progress, completed, completion, reducedMotion)
    }
}
