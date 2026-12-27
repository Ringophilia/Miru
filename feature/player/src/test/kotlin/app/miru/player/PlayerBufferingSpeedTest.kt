// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.player

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerBufferingSpeedTest {
    @Test fun detectsOnlyLiveHttpNetworkStreams() {
        assertTrue(PlayerBufferingSpeed.isNetworkPlaybackUrl("https://cdn.example.com/video.m3u8", null))
        assertTrue(PlayerBufferingSpeed.isNetworkPlaybackUrl("http://127.0.0.1:8080/video.mp4", null))
        assertFalse(PlayerBufferingSpeed.isNetworkPlaybackUrl("https://cdn.example.com/video.m3u8", "offline-123"))
        assertFalse(PlayerBufferingSpeed.isNetworkPlaybackUrl("file:///cache/local.mp4", null))
        assertFalse(PlayerBufferingSpeed.isNetworkPlaybackUrl("content://media/external/video/42", null))
    }

    @Test fun computesAndFormatsBytesPerSecondCleanly() {
        assertEquals(0L, PlayerBufferingSpeed.computeBytesPerSecond(-100L, 500L))
        assertEquals(0L, PlayerBufferingSpeed.computeBytesPerSecond(100L, 0L))
        assertEquals(204_800L, PlayerBufferingSpeed.computeBytesPerSecond(102_400L, 500L))

        assertNull(PlayerBufferingSpeed.formatSpeed(0L))
        assertNull(PlayerBufferingSpeed.formatSpeed(1023L))
        assertEquals("1 KB/s", PlayerBufferingSpeed.formatSpeed(1024L))
        assertEquals("512 KB/s", PlayerBufferingSpeed.formatSpeed(512L * 1024L))
        assertEquals("1.0 MB/s", PlayerBufferingSpeed.formatSpeed(1024L * 1024L))
        assertEquals("2.5 MB/s", PlayerBufferingSpeed.formatSpeed((2.5 * 1024 * 1024).toLong()))
    }

    @Test fun allPlayerNoticesHaveValidStringResources() {
        assertTrue(PlayerNotice.entries.all { it.messageRes != 0 })
    }

    @Test fun localizedSpeedKeepsQuarterStepsAndDecimalSeparator() {
        assertEquals("1,25", playbackRateNumber(1.25f, Locale.GERMANY))
        assertEquals("2,0", playbackRateNumber(2f, Locale.FRANCE))
        assertEquals("0.75", playbackRateNumber(0.75f, Locale.US))
        assertEquals("2,5 MB/s", PlayerBufferingSpeed.formatSpeed(2_621_440L, Locale.GERMANY))
    }
}
