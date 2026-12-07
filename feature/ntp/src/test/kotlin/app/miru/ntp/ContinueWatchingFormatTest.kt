// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.ntp

import org.junit.Assert.assertEquals
import org.junit.Test

class ContinueWatchingFormatTest {
    @Test
    fun formatsMinutesAndHoursDeterministically() {
        assertEquals("0:00", formatContinueTime(0L))
        assertEquals("0:00", formatContinueTime(-5_000L))
        assertEquals("0:42", formatContinueTime(42_500L))
        assertEquals("12:34", formatContinueTime((12 * 60 + 34) * 1_000L))
        assertEquals("1:05:09", formatContinueTime((3600 + 5 * 60 + 9) * 1_000L))
    }

    @Test
    fun progressFractionClampsWithinVisibleBounds() {
        val nearStart = ContinueWatchingItem("k", "T", "https://a.test", "a.test", 1_000L, 1_000_000L)
        assertEquals(0.02f, nearStart.progressFraction, 0.001f)
        val mid = ContinueWatchingItem("k", "T", "https://a.test", "a.test", 60_000L, 120_000L)
        assertEquals(0.50f, mid.progressFraction, 0.001f)
        val nearEnd = ContinueWatchingItem("k", "T", "https://a.test", "a.test", 119_900L, 120_000L)
        assertEquals(0.99f, nearEnd.progressFraction, 0.001f)
    }
}
