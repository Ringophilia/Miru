// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import java.util.UUID

/** Only the replacement created after closing the last regular tab is available for reuse. */
internal class ChromiumTabCreation(private val tabs: MutableMap<String, ChromiumTabRecord>) {
    private var replacementId: String? = null

    fun ensureRegularTab() {
        if (tabs.values.none { !it.isPrivate }) {
            replacementId = open(NEW_TAB_URL, isPrivate = false).id
        }
    }

    fun open(url: String, isPrivate: Boolean): ChromiumTabRecord {
        if (!isPrivate) {
            val replacement = replacementId?.let(tabs::get)
            // The first explicit + claims the replacement, so another + creates a new tab
            // and Undo cannot discard a blank tab the user has chosen to keep.
            replacementId = null
            if (url == NEW_TAB_URL && replacement?.url == NEW_TAB_URL) return replacement
        }
        val id = UUID.randomUUID().toString()
        return ChromiumTabRecord(id = id, isPrivate = isPrivate, url = url).also { tabs[id] = it }
    }

    fun onNavigation(id: String, url: String) {
        if (id == replacementId && url != NEW_TAB_URL) replacementId = null
    }

    fun beforeUndo(batch: ChromiumSessionStore.ClosedTabBatch) {
        val id = replacementId ?: return
        if (batch.tabs.none { !it.state.isPrivate }) return
        if (tabs[id]?.url == NEW_TAB_URL) tabs.remove(id)
        replacementId = null
    }
}
