// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueWatchingPolicyTest {
    @Test
    fun sanitizedContinuePageUrlAllowsHttpHttpsAndRejectsCredentialsOrOtherSchemes() {
        assertEquals(
            "https://m.bilibili.com/video/BV1xx411c7mD?p=2",
            PlaybackPolicy.sanitizedContinuePageUrl("  https://m.bilibili.com/video/BV1xx411c7mD?p=2  "),
        )
        assertEquals(
            "http://example.com/watch",
            PlaybackPolicy.sanitizedContinuePageUrl("http://example.com/watch"),
        )
        assertEquals("", PlaybackPolicy.sanitizedContinuePageUrl("https://user:secret@example.com/watch"))
        assertEquals("", PlaybackPolicy.sanitizedContinuePageUrl("file:///sdcard/movie.mp4"))
        assertEquals("", PlaybackPolicy.sanitizedContinuePageUrl("content://media/external/video/1"))
        assertEquals("", PlaybackPolicy.sanitizedContinuePageUrl("javascript:alert(1)"))
        assertEquals("", PlaybackPolicy.sanitizedContinuePageUrl("https://example.com/has space"))
    }

    @Test
    fun sanitizedContinueTitleStripsControlCharsAndCapsLength() {
        assertEquals("Episode 1 - Intro", PlaybackPolicy.sanitizedContinueTitle("  Episode 1\n\t- Intro  "))
        val longTitle = "A".repeat(200)
        assertEquals(120, PlaybackPolicy.sanitizedContinueTitle(longTitle).length)
    }

    @Test
    fun eligibilityMatchesResumeWindowAndRequiresSafeTarget() {
        assertTrue(
            PlaybackPolicy.isContinueWatchingEligible(
                positionMs = 30_000L,
                durationMs = 120_000L,
                pageUrl = "https://example.com/watch",
                offlineId = "",
            ),
        )
        assertTrue(
            PlaybackPolicy.isContinueWatchingEligible(
                positionMs = 30_000L,
                durationMs = 120_000L,
                pageUrl = "",
                offlineId = "offline-uuid-1",
            ),
        )
        // Too close to start (<= 5s)
        assertFalse(
            PlaybackPolicy.isContinueWatchingEligible(
                positionMs = 4_900L,
                durationMs = 120_000L,
                pageUrl = "https://example.com/watch",
                offlineId = "",
            ),
        )
        // Too close to end (<= 15s remaining)
        assertFalse(
            PlaybackPolicy.isContinueWatchingEligible(
                positionMs = 106_000L,
                durationMs = 120_000L,
                pageUrl = "https://example.com/watch",
                offlineId = "",
            ),
        )
        // Neither safe pageUrl nor offlineId -> never show raw media link
        assertFalse(
            PlaybackPolicy.isContinueWatchingEligible(
                positionMs = 30_000L,
                durationMs = 120_000L,
                pageUrl = "",
                offlineId = "",
            ),
        )
    }
}
