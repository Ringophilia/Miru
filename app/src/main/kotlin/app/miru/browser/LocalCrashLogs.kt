// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser

import android.content.Context
import android.os.Build
import app.miru.common.CrashLogSanitizer
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal data class LocalCrashLogSummary(
    val count: Int = 0,
    val totalBytes: Long = 0L,
)

/**
 * Local-only crash recorder (§12.1). Writes sanitized uncaught-exception traces into
 * `noBackupFilesDir/crash-logs` (excluded from cloud backup) and never transmits anything over
 * the network. Installed strictly in the main browser process.
 */
internal object LocalCrashLogs {
    private const val DIR_NAME = "crash-logs"
    private const val MAX_FILES = 5
    @Volatile private var installed = false

    fun install(context: Context, versionName: String) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
            val app = context.applicationContext
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching { record(app, versionName, thread.name, throwable) }
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    internal fun record(context: Context, versionName: String, threadName: String, throwable: Throwable) {
        val dir = directory(context).apply { mkdirs() }
        val now = System.currentTimeMillis()
        val stack = StringWriter().also { sw -> throwable.printStackTrace(PrintWriter(sw)) }.toString()
        val payload = buildString {
            appendLine("timestamp_utc=${formatUtc(now)}")
            appendLine("version=$versionName")
            appendLine("android_sdk=${Build.VERSION.SDK_INT}")
            appendLine("abi=${Build.SUPPORTED_ABIS.firstOrNull().orEmpty()}")
            appendLine("thread=$threadName")
            appendLine("---")
            append(CrashLogSanitizer.sanitize(stack))
        }
        val target = File(dir, "crash-$now.log")
        target.writeText(payload, Charsets.UTF_8)
        prune(dir)
    }

    fun summary(context: Context): LocalCrashLogSummary {
        val files = listFiles(context)
        return LocalCrashLogSummary(
            count = files.size,
            totalBytes = files.sumOf { it.length() },
        )
    }

    fun buildExportText(
        context: Context,
        versionName: String,
        engineVersion: String,
        adblockVersion: String?,
    ): String {
        val files = listFiles(context)
        return buildString {
            appendLine("Miru Local Diagnostic Log")
            appendLine("exported_utc=${formatUtc(System.currentTimeMillis())}")
            appendLine("app_version=$versionName")
            appendLine("engine=$engineVersion")
            if (!adblockVersion.isNullOrBlank()) appendLine("adblock=$adblockVersion")
            appendLine("android_sdk=${Build.VERSION.SDK_INT}")
            appendLine("device_abi=${Build.SUPPORTED_ABIS.joinToString(",")}")
            appendLine("crash_log_files=${files.size}")
            appendLine()
            if (files.isEmpty()) {
                appendLine("No local crash logs recorded.")
            } else {
                files.forEachIndexed { index, file ->
                    appendLine("=== Crash #${index + 1} (${file.name}) ===")
                    val body = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("<unreadable>")
                    appendLine(CrashLogSanitizer.sanitize(body).trimEnd())
                    appendLine()
                }
            }
        }
    }

    /** The About screen reports what actually remains after a partial failure. */
    fun clear(context: Context): Int {
        listFiles(context).forEach { file -> runCatching { file.delete() } }
        return listFiles(context).size
    }

    private fun directory(context: Context): File =
        File(context.applicationContext.noBackupFilesDir, DIR_NAME)

    private fun listFiles(context: Context): List<File> =
        directory(context)
            .listFiles { file -> file.isFile && file.name.startsWith("crash-") && file.name.endsWith(".log") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

    private fun prune(dir: File) {
        val files = dir
            .listFiles { file -> file.isFile && file.name.startsWith("crash-") && file.name.endsWith(".log") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        files.drop(MAX_FILES).forEach { runCatching { it.delete() } }
    }

    private fun formatUtc(epochMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(epochMs))
    }
}
