// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.player

import androidx.core.graphics.createBitmap
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.SurfaceView
import app.miru.common.replaceAtomically
import java.io.File
import java.io.IOException

/**
 * Stores compact 16:9 JPEG frames for non-private Continue Watching cards under
 * `noBackupFilesDir` (excluded from cloud backup) and prunes files whenever progress is cleared.
 */
internal object ContinueWatchingThumbnails {
    private const val DIR_NAME = "continue-watching"
    private const val WIDTH = 320
    private const val HEIGHT = 180
    private val keyPattern = Regex("^[a-f0-9]{16,64}$")

    private val workerHandler: Handler by lazy {
        val thread = HandlerThread("miru-cw-thumb").apply { isDaemon = true; start() }
        Handler(thread.looper)
    }

    private fun directory(context: Context): File =
        File(context.applicationContext.noBackupFilesDir, DIR_NAME)

    internal fun fileFor(context: Context, key: String): File? {
        if (!keyPattern.matches(key)) return null
        return File(directory(context), "$key.jpg")
    }

    internal fun existingPath(context: Context, key: String): String? {
        val file = fileFor(context, key) ?: return null
        return file.takeIf { it.isFile && it.length() > 0L }?.absolutePath
    }

    internal fun capture(context: Context, key: String, surfaceView: SurfaceView?): Boolean {
        val targetFile = fileFor(context, key) ?: return false
        val view = surfaceView ?: return false
        val surface = runCatching { view.holder.surface }.getOrNull() ?: return false
        if (!surface.isValid || view.width <= 0 || view.height <= 0) return false
        val bitmap = runCatching { createBitmap(WIDTH, HEIGHT) }.getOrNull() ?: return false
        val started = runCatching {
            PixelCopy.request(
                view,
                bitmap,
                { result ->
                    try {
                        if (result == PixelCopy.SUCCESS) {
                            writeAtomically(targetFile, bitmap)
                        }
                    } finally {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    }
                },
                workerHandler,
            )
            true
        }.getOrDefault(false)
        if (!started && !bitmap.isRecycled) bitmap.recycle()
        return started
    }

    internal fun delete(context: Context, key: String) {
        fileFor(context, key)?.let(::deleteThumbnail)
    }

    internal fun clearAll(context: Context) = pruneExcept(context, emptySet())

    internal fun pruneExcept(context: Context, keepKeys: Set<String>) {
        val allowed = keepKeys.mapTo(HashSet()) { "$it.jpg" }
        directory(context).listFiles()?.forEach { file ->
            if (file.name !in allowed) deleteThumbnail(file)
        }
    }

    private fun deleteThumbnail(file: File) {
        if (!file.delete() && file.exists()) {
            android.util.Log.w("MiruThumbnails", "Could not delete playback thumbnail")
        }
    }

    private fun writeAtomically(target: File, bitmap: Bitmap) {
        try {
            target.replaceAtomically { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 78, out)) throw IOException("JPEG encoding failed")
            }
        } catch (_: IOException) {
            // The previous preview remains valid. A later frame can refresh it.
            android.util.Log.w("MiruThumbnails", "Could not save playback thumbnail")
        }
    }
}
