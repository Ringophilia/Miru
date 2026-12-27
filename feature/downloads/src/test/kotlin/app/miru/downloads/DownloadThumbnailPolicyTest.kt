// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadThumbnailPolicyTest {
    @Test
    fun supportsOnlyCompletedOrdinaryImageAndVideoDownloads() {
        assertTrue(DownloadThumbnailPolicy.supportsThumbnail(DownloadCategory.IMAGE, completed = true, offline = false, destUri = "content://media/1"))
        assertTrue(DownloadThumbnailPolicy.supportsThumbnail(DownloadCategory.VIDEO, completed = true, offline = false, destUri = "content://media/2"))
        assertFalse(DownloadThumbnailPolicy.supportsThumbnail(DownloadCategory.VIDEO, completed = false, offline = false, destUri = "content://media/2"))
        assertFalse(DownloadThumbnailPolicy.supportsThumbnail(DownloadCategory.VIDEO, completed = true, offline = true, destUri = "content://media/2"))
        assertFalse(DownloadThumbnailPolicy.supportsThumbnail(DownloadCategory.DOCUMENT, completed = true, offline = false, destUri = "content://media/3"))
        assertFalse(DownloadThumbnailPolicy.supportsThumbnail(DownloadCategory.IMAGE, completed = true, offline = false, destUri = null))
    }

    @Test
    fun sampleSizeHalvesUntilFittingTarget() {
        assertEquals(1, DownloadThumbnailPolicy.computeSampleSize(96, 96, 96))
        assertEquals(1, DownloadThumbnailPolicy.computeSampleSize(150, 150, 96))
        assertEquals(2, DownloadThumbnailPolicy.computeSampleSize(256, 256, 96))
        assertEquals(8, DownloadThumbnailPolicy.computeSampleSize(1024, 768, 96))
        assertEquals(64, DownloadThumbnailPolicy.computeSampleSize(8192, 32, 96))
        assertEquals(64, DownloadThumbnailPolicy.computeSampleSize(32, 8192, 96))
        assertEquals(1 shl 30, DownloadThumbnailPolicy.computeSampleSize(Int.MAX_VALUE, 1, 1))
    }
}
