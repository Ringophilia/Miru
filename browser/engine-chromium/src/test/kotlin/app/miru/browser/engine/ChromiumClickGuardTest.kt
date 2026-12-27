// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChromiumClickGuardTest {
    private var now = 1_000L
    private val guard = ChromiumClickGuard { now }
    private val link = "https://reader.example/article?id=5"

    @Test fun explicitClickIsBoundToOneTargetAndCannotBeReplayed() {
        guard.rememberLink(link)
        assertFalse(guard.consumeLink("https://other.example/"))
        assertFalse(guard.consumeLink(link + "0"))
        assertTrue(guard.consumeLink(link))
        assertFalse(guard.consumeLink(link))
    }

    @Test fun clicksExpireAndDoNotSurviveNavigation() {
        guard.rememberLink(link)
        now += 1_001
        assertFalse(guard.consumeLink(link))
        guard.rememberLink(link)
        guard.reset()
        assertFalse(guard.consumeLink(link))
        guard.rememberLink("javascript:void(0)")
        assertFalse(guard.consumeLink("javascript:void(0)"))
    }

    @Test fun getFormsMayChangeOnlyTheirQueryAndButtonsAreSingleUse() {
        guard.rememberLink(link, isGetForm = true)
        assertFalse(guard.consumeLink("https://reader.example/article2?q=test"))
        assertFalse(guard.consumeLink("https://other.example/article?q=test"))
        assertTrue(guard.consumeLink("https://reader.example/article?q=test"))
        guard.rememberButton()
        assertTrue(guard.consumeButton())
        assertFalse(guard.consumeButton())
        guard.rememberButton()
        now += 800
        assertFalse(guard.consumeButton())
    }

    @Test fun sameSiteChecksLabelBoundariesAndHandlesLocalHosts() {
        val source = "example.co.uk"
        assertTrue(ChromiumClickGuard.belongsToSite(source, "https://login.example.co.uk/sign-in"))
        assertFalse(ChromiumClickGuard.belongsToSite(source, "https://other.co.uk/"))
        assertFalse(ChromiumClickGuard.belongsToSite(source, "https://example.co.uk.other.example/"))
        assertFalse(ChromiumClickGuard.belongsToSite(source, "about:blank"))
        assertTrue(ChromiumClickGuard.belongsToSite("127.0.0.1", "http://127.0.0.1:8001/"))
        assertFalse(ChromiumClickGuard.belongsToSite("127.0.0.1", "http://localhost/"))
    }
}
