// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory bounded ring buffer of recently blocked network URLs per tab.
 * Never persisted to disk and cleared on navigation, reload, tab close, or private-session teardown.
 */
internal class TabBlockedLog(private val maxPerTab: Int = MAX_ENTRIES_PER_TAB) {
    private val entries = ConcurrentHashMap<String, ArrayDeque<String>>()

    fun record(tabId: String, blockedUrl: String): List<String> {
        val clean = blockedUrl.trim()
        if (clean.isEmpty()) return recentFor(tabId)
        val deque = entries.computeIfAbsent(tabId) { ArrayDeque() }
        synchronized(deque) {
            deque.addFirst(clean)
            while (deque.size > maxPerTab) deque.removeLast()
            return deque.toList()
        }
    }

    fun recentFor(tabId: String): List<String> {
        val deque = entries[tabId] ?: return emptyList()
        synchronized(deque) {
            return deque.toList()
        }
    }

    fun clearTab(tabId: String) {
        entries.remove(tabId)
    }

    fun clearTabs(tabIds: Collection<String>) {
        tabIds.forEach { entries.remove(it) }
    }

    companion object {
        const val MAX_ENTRIES_PER_TAB = 100
    }
}
