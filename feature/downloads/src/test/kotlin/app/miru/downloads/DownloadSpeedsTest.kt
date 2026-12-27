// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadSpeedsTest {
    @Test fun samplesOnlyRunningTransfersAndResetsOnPauseRollbackOrRemoval() {
        val speeds = DownloadSpeeds()
        val base = DownloadEntity("file", "https://example.org", "out.mp4", "video/mp4", status = "running")
        fun sample(ms: Long, bytes: Long, status: String = "running") =
            speeds.items(listOf(base.copy(downloadedBytes = bytes, status = status)), ms * 1_000_000).single().speedBytesPerSec
        assertEquals(0L, sample(0, 0))
        assertEquals(0L, sample(100, 10))
        assertEquals(200L, sample(500, 100))
        assertEquals(200L, sample(700, 250))
        assertEquals(0L, sample(800, 0))
        assertEquals(600L, sample(1_300, 300))
        assertEquals(0L, sample(1_301, 300, "paused"))
        assertEquals(0L, sample(2_000, 350))
        assertEquals(100L, sample(2_500, 400))
        speeds.items(emptyList(), 3_000_000_000)
        assertEquals(0L, sample(4_000, 500))
        assertEquals(0L, sample(4_500, 550, "completed"))
    }
}
