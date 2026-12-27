// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.capability

import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.miru.browser.DownloadTestServer
import app.miru.browser.MainActivity
import app.miru.downloads.DownloadCoordinator
import app.miru.downloads.DownloadRequest
import app.miru.downloads.MiruDownloadService
import app.miru.downloads.R
import java.util.concurrent.CountDownLatch
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IsolatedDownloadNotificationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun privateNotificationResumesAfterServiceExitAndDoesNotShowFileName() {
        val context = compose.activity.applicationContext
        assumeTrue(context.packageName == "app.miru.browser.validation")
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName, android.Manifest.permission.POST_NOTIFICATIONS,
            )
        }
        val downloads = DownloadCoordinator.get(context)
        val notifications = context.getSystemService(NotificationManager::class.java)
        val ready = CountDownLatch(1)
        val name = "miru-private-${System.nanoTime()}.bin"
        DownloadTestServer(size = 512 * 1024L, releaseBody = ready).use { server ->
            val id = downloads.enqueue(DownloadRequest("${server.origin}/file", fileName = name, isPrivate = true))
            fun status() = downloads.downloads.value.firstOrNull { it.id == id }?.status
            fun posted() = notifications.activeNotifications.firstOrNull { it.tag == id }?.notification
            fun stopped() = notifications.activeNotifications.none { it.id == MiruDownloadService.FOREGROUND_ID }
            fun checkPrivate(note: Notification) {
                assertEquals(Notification.VISIBILITY_SECRET, note.visibility)
                assertTrue(note.flags and Notification.FLAG_LOCAL_ONLY != 0)
                assertEquals(context.getString(R.string.download_private_title),
                    note.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
                assertFalse(note.extras.toString().contains(name))
            }
            try {
                compose.waitUntil(10_000) { status() == "running" && posted()?.actions?.size == 2 }
                val running = checkNotNull(posted())
                checkPrivate(running)
                running.actions.first().actionIntent.send()
                compose.waitUntil(12_000) { status() == "paused" && stopped() && posted()?.actions?.size == 1 }
                val paused = checkNotNull(posted())
                checkPrivate(paused)
                ready.countDown()
                paused.actions.single().actionIntent.send()
                compose.waitUntil(20_000) { status() == "completed" && stopped() && posted()?.contentIntent != null }
                checkPrivate(checkNotNull(posted()))
            } finally {
                ready.countDown()
                downloads.delete(id, deleteFile = true)
                compose.waitUntil(10_000) { status() == null && posted() == null }
            }
        }
    }
}
