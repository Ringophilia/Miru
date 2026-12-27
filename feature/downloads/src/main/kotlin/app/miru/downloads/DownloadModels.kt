// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.downloads

import app.miru.common.closeOnDiscard

data class DownloadRequest(
    val url: String,
    val fileName: String? = null,
    val mimeType: String? = null,
    val contentLength: Long = -1,
    val headers: Map<String, String> = emptyMap(),
    val sourcePage: String? = null,
    val isPrivate: Boolean = false,
    val directoryUri: String? = null,
    val bodyStream: java.io.InputStream? = null,
) : java.io.Closeable {
    override fun close() = bodyStream.closeOnDiscard()
}

enum class DownloadCategory { ALL, VIDEO, AUDIO, IMAGE, DOCUMENT, ARCHIVE, PACKAGE, OTHER }
data class DownloadItem(
    val id: String,
    val url: String,
    val fileName: String,
    val mimeType: String,
    val destUri: String? = null,
    val totalBytes: Long = -1,
    val downloadedBytes: Long = 0,
    val status: String = "queued",
    val error: String? = null,
    val sourcePage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
    val directoryUri: String? = null,
    val category: DownloadCategory = DownloadCategory.OTHER,
    val speedBytesPerSec: Long = 0,
    val isPrivate: Boolean = false,
)
data class DownloadPreferences(
    val askBeforeDownload: Boolean = true,
    val maxConcurrent: Int = 3,
    val threadsPerFile: Int = 4,
    val directoryUri: String? = null,
    val deleteFileWithRecord: Boolean = true,
    val videoWifiOnly: Boolean = false,
)

internal object DownloadNetworkPolicy {
    fun canTransfer(category: DownloadCategory, videoWifiOnly: Boolean, hasInternet: Boolean, isUnmetered: Boolean): Boolean =
        hasInternet && !(videoWifiOnly && category == DownloadCategory.VIDEO && !isUnmetered)
}

internal fun DownloadEntity.item(speedBytesPerSec: Long = 0L) = DownloadItem(id, url, fileName, mimeType, destUri, totalBytes, downloadedBytes, status, error, sourcePage, createdAt, completedAt, directoryUri, DownloadLogic.category(fileName, mimeType), speedBytesPerSec, isPrivate)

/** One sequential Room collector owns these samples. Finished rows need no timer or history. */
internal class DownloadSpeeds {
    private data class Sample(val bytes: Long, val atNanos: Long, val speed: Long)
    private val samples = mutableMapOf<String, Sample>()

    fun items(rows: List<DownloadEntity>, now: Long): List<DownloadItem> {
        val active = mutableSetOf<String>()
        val items = rows.map { row ->
            if (row.status != "running") return@map row.item()
            active.add(row.id)
            val old = samples[row.id]
            val bytes = row.downloadedBytes
            val sample = when {
                old == null || bytes < old.bytes -> Sample(bytes, now, 0)
                now - old.atNanos < 500_000_000L -> old
                else -> Sample(bytes, now, ((bytes - old.bytes) * 1_000_000_000.0 / (now - old.atNanos)).toLong())
            }
            samples[row.id] = sample
            row.item(speedBytesPerSec = sample.speed)
        }
        samples.keys.retainAll(active)
        return items
    }
}
