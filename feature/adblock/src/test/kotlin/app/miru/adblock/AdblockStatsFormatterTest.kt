// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdblockStatsFormatterTest {
    @Test
    fun groupsBlockedUrlsByHostDescendingAndRespectsCap() {
        val urls = listOf(
            "https://ads.example.com/a.js",
            "https://tracker.net/pixel.gif",
            "https://ADS.EXAMPLE.COM/b.js",
            "https://ads.example.com/c.js",
            "not-a-valid-url",
            "https://cdn.tracker.io/1.js",
            "https://tracker.net/2.js",
        )
        val grouped = AdblockStatsFormatter.groupByHost(urls)
        assertEquals(3, grouped.size)
        assertEquals("ads.example.com", grouped[0].host)
        assertEquals(3, grouped[0].count)
        assertEquals("https://ads.example.com/a.js", grouped[0].sampleUrl)
        assertEquals("tracker.net", grouped[1].host)
        assertEquals(2, grouped[1].count)
        assertEquals("cdn.tracker.io", grouped[2].host)
        assertEquals(1, grouped[2].count)
        assertTrue(AdblockStatsFormatter.groupByHost(emptyList()).isEmpty())
    }

    @Test
    fun formatsEstimatedBandwidthSavedAcrossUnits() {
        assertEquals("400 KB", AdblockStatsFormatter.formatEstimatedSaved(10L))
        assertEquals("3.9 MB", AdblockStatsFormatter.formatEstimatedSaved(100L))
        assertEquals("1.1 GB", AdblockStatsFormatter.formatEstimatedSaved(30_000L))
        assertEquals("3,9 MB", AdblockStatsFormatter.formatEstimatedSaved(100L, java.util.Locale.GERMANY))
    }
}
