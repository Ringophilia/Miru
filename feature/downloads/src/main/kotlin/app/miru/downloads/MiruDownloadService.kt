// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.downloads

import androidx.core.net.toUri
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

class MiruDownloadService : Service() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private lateinit var coordinator:DownloadCoordinator
    private lateinit var notifications:NotificationManager
    private val updates = DownloadNotificationUpdates(System.currentTimeMillis())
    companion object { const val CHANNEL="miru_downloads"; const val GROUP="miru_download_group"; const val FOREGROUND_ID=3000
        internal const val ITEM_ID = 4000
    }
    override fun onCreate() {
        super.onCreate(); coordinator=DownloadCoordinator.get(this); notifications=getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL,getString(R.string.downloads_title),NotificationManager.IMPORTANCE_LOW))
        // Removing a group summary also cancels its children. Paused and completed downloads
        // must still have working actions after this temporary foreground service exits.
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.downloads_title))
            .setContentText(getString(R.string.download_preparing))
            .setOngoing(true).build()
        ServiceCompat.startForeground(this,FOREGROUND_ID,notification,if(Build.VERSION.SDK_INT>=29)ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        coordinator.serviceStarted()
        scope.launch {
            var receivedRows = false
            coordinator.downloads.collectLatest { items ->
                if (items.isNotEmpty()) receivedRows = true
                val now = SystemClock.elapsedRealtime()
                items.forEach { item ->
                    when (updates.next(item, now)) {
                        DownloadNotificationUpdates.Action.SHOW -> updateNotification(item)
                        DownloadNotificationUpdates.Action.CANCEL -> notifications.cancel(item.id, ITEM_ID)
                        DownloadNotificationUpdates.Action.NONE -> Unit
                    }
                }
                // A new or resumed job cancels the idle grace period immediately.
                if (receivedRows && items.none { it.active }) {
                    delay(750)
                    if (coordinator.downloads.value.none { it.active }) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val id=intent?.getStringExtra("id")
        if(id!=null) when(intent.action) { "pause"->coordinator.pause(id); "resume"->coordinator.resume(id); "cancel"->coordinator.cancel(id) }
        coordinator.serviceStarted(); return START_NOT_STICKY
    }
    override fun onTimeout(startId:Int,fgsType:Int) { coordinator.pauseAll(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    override fun onDestroy() { scope.cancel(); coordinator.serviceStopped(); super.onDestroy() }
    override fun onBind(intent:Intent?):IBinder?=null
    private fun action(id: String, action: String): PendingIntent {
        val command = Intent(this, MiruDownloadService::class.java).setAction(action).putExtra("id", id)
        // Two UUIDs can have the same hash. Intent identity does not include extras.
        command.data = Uri.Builder().scheme("miru-download").authority("action").appendPath(id).build()
        return PendingIntent.getForegroundService(
            this, 0, command, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
    private fun updateNotification(item:DownloadItem) {
        val active = item.active
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(if (item.status == "completed") android.R.drawable.stat_sys_download_done else android.R.drawable.stat_sys_download)
            .setContentTitle(if (item.isPrivate) getString(R.string.download_private_title) else item.fileName)
            .setOnlyAlertOnce(true).setGroup(GROUP).setOngoing(active)
        if (item.isPrivate) builder.setVisibility(NotificationCompat.VISIBILITY_SECRET).setLocalOnly(true)
        builder.setContentText(downloadStatusLabel(this,item))
        if(active) {
            builder.setProgress(100,if(item.totalBytes>0)(100*item.downloadedBytes/item.totalBytes).toInt() else 0,item.totalBytes<=0)
            builder.addAction(android.R.drawable.ic_media_pause,getString(R.string.download_pause),action(item.id,"pause"))
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel,getString(R.string.download_cancel),action(item.id,"cancel"))
        } else if(item.status in setOf("paused","failed")) builder.addAction(android.R.drawable.ic_media_play,getString(R.string.download_resume),action(item.id,"resume"))
        if(item.status=="completed" && item.destUri!=null) {
            val open=Intent(Intent.ACTION_VIEW).setDataAndType(item.destUri.toUri(),item.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            builder.setContentIntent(PendingIntent.getActivity(this,0,open,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true)
        }
        try {
            notifications.notify(item.id, ITEM_ID, builder.build())
        } catch (_: SecurityException) {
            // Notification permission can be revoked while a download is running.
        }
    }
}

internal fun downloadStatusLabel(context:android.content.Context,item:DownloadItem):String {
    if(item.status == "failed" && item.error?.startsWith("HTTP_") == true) return context.getString(R.string.download_http_error, item.error.removePrefix("HTTP_"))
    return when(item.status) {
    "running" -> {
        val locale = context.resources.configuration.locales[0]
        val total = if (item.totalBytes >= 0) formatDownloadBytes(item.totalBytes, locale)
            else context.getString(R.string.download_unknown_size)
        val progress = "${formatDownloadBytes(item.downloadedBytes, locale)} / $total"
        if (item.speedBytesPerSec > 0 && item.totalBytes > item.downloadedBytes) {
            val seconds = 1 + (item.totalBytes - item.downloadedBytes - 1) / item.speedBytesPerSec
            context.resources.getQuantityString(
                R.plurals.download_progress_speed, seconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                progress, formatDownloadBytes(item.speedBytesPerSec, locale), seconds,
            )
        } else progress
    }
    "completed" -> context.getString(R.string.download_completed)
    "paused" -> context.getString(R.string.download_paused)
    "waiting_network" -> context.getString(R.string.download_waiting_network)
    "queued" -> context.getString(R.string.download_queued)
    "cancelled" -> context.getString(R.string.download_cancelled)
    else -> context.getString(when(item.error) { "AUTH_REQUIRED" -> R.string.download_auth_error; "DIRECTORY_REQUIRED","DIRECTORY" -> R.string.download_directory_error; "STORAGE" -> R.string.download_storage_error; "SOURCE_EXPIRED" -> R.string.download_source_error; "FOREGROUND_REQUIRED" -> R.string.download_foreground_error; else -> R.string.download_network_error })
    }
}
internal fun formatDownloadBytes(bytes: Long, locale: Locale): String = when {
    bytes < 1024 -> String.format(locale, "%d B", bytes)
    bytes < 1024 * 1024 -> String.format(locale, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(locale, "%.1f MB", bytes / (1024.0 * 1024))
    else -> String.format(locale, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
}
