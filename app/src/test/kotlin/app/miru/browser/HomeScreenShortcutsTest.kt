// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeScreenShortcutsTest {
    @Test
    fun eligibilityBlocksPrivateTabsAndNonHttpSchemes() {
        assertTrue(HomeScreenShortcuts.isPinEligible("https://m.bilibili.com/video/BV1", isPrivate = false))
        assertTrue(HomeScreenShortcuts.isPinEligible("http://192.168.1.1/status", isPrivate = false))
        assertFalse(HomeScreenShortcuts.isPinEligible("https://m.bilibili.com/", isPrivate = true))
        assertFalse(HomeScreenShortcuts.isPinEligible("about:newtab", isPrivate = false))
        assertFalse(HomeScreenShortcuts.isPinEligible("javascript:alert(1)", isPrivate = false))
        assertFalse(HomeScreenShortcuts.isPinEligible("data:text/html,hi", isPrivate = false))
        assertFalse(HomeScreenShortcuts.isPinEligible("https://", isPrivate = false))
    }

    @Test
    fun defaultTitleNormalizesWhitespaceAndFallsBackToHost() {
        assertEquals("GitHub", HomeScreenShortcuts.defaultTitle("  GitHub  \n ", "https://github.com"))
        assertEquals("example.org", HomeScreenShortcuts.defaultTitle("   ", "https://www.example.org/path"))
        assertEquals(40, HomeScreenShortcuts.defaultTitle("A".repeat(80), "https://example.org").length)
    }

    @Test
    fun shortcutIdsAreStablePerUrlAndMonogramsHandleCjkAndLatin() {
        val id1 = HomeScreenShortcuts.shortcutIdFor("https://m.bilibili.com/")
        val id2 = HomeScreenShortcuts.shortcutIdFor("https://m.bilibili.com/")
        val id3 = HomeScreenShortcuts.shortcutIdFor("https://www.zhihu.com/")
        assertEquals(id1, id2)
        assertNotEquals(id1, id3)
        assertTrue(id1.startsWith("miru-site-"))

        assertEquals("G", HomeScreenShortcuts.monogramLetter("github", "https://github.com"))
        assertEquals("哔", HomeScreenShortcuts.monogramLetter("哔哩哔哩", "https://m.bilibili.com"))
        assertEquals("E", HomeScreenShortcuts.monogramLetter("...", "https://www.example.com"))
    }
}
