// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.downloads

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadDateGroupTest {
    @Test fun bucketsClassifyTodayYesterdayThisWeekAndEarlier() {
        val zone = ZoneOffset.UTC
        // Wednesday 2026-11-25
        val today = LocalDate.of(2026, 11, 25)
        val dates = DownloadDateBoundaries(zone, today, Locale.CHINA)
        fun epoch(date: LocalDate) = date.atTime(12, 0).toInstant(zone).toEpochMilli()

        assertEquals(DownloadDateGroup.TODAY, dates.group(epoch(today)))
        assertEquals(DownloadDateGroup.YESTERDAY, dates.group(epoch(today.minusDays(1))))
        assertEquals(DownloadDateGroup.THIS_WEEK, dates.group(epoch(today.minusDays(2))))
        assertEquals(DownloadDateGroup.EARLIER, dates.group(epoch(today.minusDays(10))))
    }

    @Test fun handlesWeekStartsAcrossNewYearAndLocalDaylightSavingChanges() {
        val zone = ZoneId.of("America/New_York")
        val today = LocalDate.of(2026, 3, 10)
        fun start(date: LocalDate) = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val us = DownloadDateBoundaries(zone, today, Locale.US)
        val uk = DownloadDateBoundaries(zone, today, Locale.UK)
        val sunday = start(today.minusDays(2))
        assertEquals(DownloadDateGroup.THIS_WEEK, us.group(sunday))
        assertEquals(DownloadDateGroup.EARLIER, us.group(sunday - 1))
        assertEquals(DownloadDateGroup.EARLIER, uk.group(sunday))
        assertEquals(DownloadDateGroup.YESTERDAY, uk.group(start(today) - 1))
        val january = DownloadDateBoundaries(zone, LocalDate.of(2026, 1, 2), Locale.UK)
        assertEquals(DownloadDateGroup.THIS_WEEK, january.group(start(LocalDate.of(2025, 12, 31))))
    }
}
