// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.player

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.SurfaceView
import java.io.File
import java.io.FileOutputStream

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

    internal fun capture(context: Context, key: String, surfaceView: SurfaceView?) {
        val targetFile = fileFor(context, key) ?: return
        val view = surfaceView ?: return
        val surface = runCatching { view.holder.surface }.getOrNull() ?: return
        if (!surface.isValid || view.width <= 0 || view.height <= 0) return
        val bitmap = runCatching { Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return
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
    }

    internal fun delete(context: Context, key: String) {
        runCatching { fileFor(context, key)?.delete() }
    }

    internal fun clearAll(context: Context) {
        runCatching {
            directory(context).listFiles()?.forEach { it.delete() }
        }
    }

    internal fun pruneExcept(context: Context, keepKeys: Set<String>) {
        runCatching {
            val allowed = keepKeys.map { "$it.jpg" }.toHashSet()
            directory(context).listFiles()?.forEach { file ->
                if (file.name !in allowed) file.delete()
            }
        }
    }

    private fun writeAtomically(target: File, bitmap: Bitmap) {
        runCatching {
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, "${target.name}.tmp")
            FileOutputStream(temp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 78, out)
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }
    }
}
