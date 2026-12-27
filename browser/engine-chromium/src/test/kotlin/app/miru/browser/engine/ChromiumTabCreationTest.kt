// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ChromiumTabCreationTest {
    private val tabs = linkedMapOf<String, ChromiumTabRecord>()
    private val creation = ChromiumTabCreation(tabs)

    @Test fun firstPlusAfterClosingAllClaimsTheReplacementOnlyOnce() {
        val first = creation.open(NEW_TAB_URL, isPrivate = false)
        val second = creation.open(NEW_TAB_URL, isPrivate = false)
        assertNotEquals(first.id, second.id)
        tabs.clear()
        creation.ensureRegularTab()
        val replacement = tabs.values.single()

        assertSame(replacement, creation.open(NEW_TAB_URL, isPrivate = false))
        assertEquals(1, tabs.size)
        val manual = creation.open(NEW_TAB_URL, isPrivate = false)
        assertNotEquals(replacement.id, manual.id)
        creation.beforeUndo(batch(first, second))
        assertEquals(listOf(replacement.id, manual.id), tabs.keys.toList())
    }

    @Test fun undoDiscardsOnlyAnUnclaimedReplacement() {
        val closed = creation.open("https://example.com", isPrivate = false)
        tabs.remove(closed.id)
        creation.ensureRegularTab()
        assertTrue(tabs.values.single().url == NEW_TAB_URL)
        creation.beforeUndo(batch(closed))
        assertTrue(tabs.isEmpty())
    }

    @Test fun privateTabsCannotConsumeOrDiscardTheRegularReplacement() {
        val privatePage = creation.open("https://private.example", isPrivate = true)
        creation.ensureRegularTab()
        val replacement = tabs.values.single { !it.isPrivate }
        val privateBlank = creation.open(NEW_TAB_URL, isPrivate = true)
        assertTrue(privateBlank.isPrivate)
        creation.open("https://private.example/other", isPrivate = true)
        tabs.remove(privatePage.id)
        creation.ensureRegularTab()
        creation.beforeUndo(batch(privatePage))
        assertSame(replacement, creation.open(NEW_TAB_URL, isPrivate = false))
        assertEquals(1, tabs.values.count { !it.isPrivate })
        assertEquals(2, tabs.values.count { it.isPrivate })
    }

    @Test fun navigationMakesTheReplacementPermanentEvenAfterReturningToANewTabPage() {
        creation.ensureRegularTab()
        val visited = tabs.values.single()
        visited.url = "https://example.com/"
        creation.onNavigation(visited.id, visited.url)
        visited.url = NEW_TAB_URL
        creation.onNavigation(visited.id, visited.url)
        val next = creation.open(NEW_TAB_URL, isPrivate = false)
        assertNotEquals(visited.id, next.id)
        assertEquals(2, tabs.size)
    }

    private fun batch(vararg closed: ChromiumTabRecord) = ChromiumSessionStore.ClosedTabBatch(
        closed.mapIndexed { index, tab -> ChromiumSessionStore.SavedTabEntry(tab.sessionState(), index) },
        selectedTabId = closed.first().id,
    )
}
