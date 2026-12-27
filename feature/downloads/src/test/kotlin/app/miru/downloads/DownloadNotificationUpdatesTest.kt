// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.downloads

import app.miru.downloads.DownloadNotificationUpdates.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadNotificationUpdatesTest {
    @Test fun progressIsRateLimitedPerFileButStateChangesRemainImmediate() {
        val notifications = DownloadNotificationUpdates(serviceStartedAt = 100)
        val running = DownloadItem("one", "https://one.test/file", "file", "video/mp4", status = "running")
        assertEquals(Action.SHOW, notifications.next(running, 0))
        assertEquals(Action.NONE, notifications.next(running.copy(downloadedBytes = 90), 250))
        assertEquals(Action.SHOW, notifications.next(running.copy(id = "two"), 260))
        assertEquals(Action.SHOW, notifications.next(running.copy(downloadedBytes = 300), 1_000))
        assertEquals(Action.SHOW, notifications.next(running.copy(status = "paused"), 1_010))
        assertEquals(Action.NONE, notifications.next(running.copy(status = "paused"), 2_010))
        assertEquals(Action.SHOW, notifications.next(running, 2_020))
        assertEquals(Action.CANCEL, notifications.next(running.copy(status = "cancelled"), 2_040))
        assertEquals(Action.NONE, notifications.next(running.copy(status = "cancelled"), 2_050))
    }

    @Test fun oldCompletionsStaySilentAndNewOnesAreDeliveredOnlyOnce() {
        val notifications = DownloadNotificationUpdates(serviceStartedAt = 100)
        val item = DownloadItem("one", "https://one.test/file", "file", "video/mp4", status = "completed")
        assertEquals(Action.NONE, notifications.next(item.copy(completedAt = 99), 0))
        assertEquals(Action.SHOW, notifications.next(item.copy(completedAt = 105), 50))
        assertEquals(Action.NONE, notifications.next(item.copy(completedAt = 105), 1_500))
    }
}
