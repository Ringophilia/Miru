// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import app.miru.browser.engine.BrowserTab
import app.miru.browser.engine.NEW_TAB_URL
import app.miru.browser.engine.SearchSuggestionClient
import app.miru.common.AddressResolver
import app.miru.common.AddressTarget
import app.miru.common.InlineDomain
import app.miru.common.InlineDomainCompletion
import app.miru.common.SearchEngine
import app.miru.data.Bookmark
import app.miru.data.BrowsingLibrary
import app.miru.data.HistoryEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class HistoryMatches(val items: List<HistoryEntry>, val inline: InlineDomain?)

/** Keep the selected suffix and visible results from the same committed edit. */
@Composable
internal fun addressHistory(library: BrowsingLibrary, tabId: String?, input: String): HistoryMatches? {
    if (input.isBlank()) return null
    return key(tabId, input, library) {
        produceState<HistoryMatches?>(null) {
            value = withContext(Dispatchers.IO) {
                val rows = library.history.suggest(input, limit = 12)
                HistoryMatches(rows, InlineDomainCompletion.find(input, rows.map { it.url }))
            }
        }.value
    }
}

@Composable
internal fun Suggestions(
    input: String,
    engine: SearchEngine,
    customSearchUrl: String,
    clipboardUrl: String?,
    onlineEnabled: Boolean,
    isPrivate: Boolean,
    client: SearchSuggestionClient,
    history: List<HistoryEntry>,
    library: BrowsingLibrary,
    tabs: List<BrowserTab>,
    selectedTabId: String?,
    onNavigate: (String) -> Unit,
    onSwitchTab: (String) -> Unit,
    onFill: (String) -> Unit,
    reducedMotion: Boolean,
) {
    val fillLabel = stringResource(R.string.fill_address)
    if (input.isBlank()) {
        if (clipboardUrl != null) {
            SuggestionArrival(0, reducedMotion) {
                ClipboardSuggestionRow(clipboardUrl, fillLabel, onNavigate, onFill)
            }
        }
        return
    }

    // Recreate the state, not just its producer. Old rows must stop being
    // clickable as soon as the input changes, even if the next lookup is slow.
    val query = input.trim()
    val bookmarks by key(library, query, selectedTabId) {
        produceState(emptyList<Bookmark>()) { value = library.bookmarks.search(query, limit = 3) }
    }
    val online by key(query, engine, onlineEnabled, isPrivate, selectedTabId, client) {
        produceState(emptyList<String>()) {
            if (onlineEnabled && !isPrivate && engine != SearchEngine.CUSTOM && query.length in 2..128) {
                delay(250)
                // The client enforces the URL, credentials and privacy checks.
                value = client.fetch(query, engine, onlineEnabled, isPrivate)
            }
        }
    }
    val target = remember(input, engine, customSearchUrl) { AddressResolver.resolve(input, engine, customSearchUrl) }
    val isSearch = remember(target, query, engine, customSearchUrl) {
        target is AddressTarget.Web && target.url == engine.search(query, customSearchUrl)
    }
    val recent = remember(history, bookmarks) {
        history.asSequence().filterNot { row -> bookmarks.any { it.url == row.url } }.take(3).toList()
    }
    val matchingTabs = remember(tabs, query, selectedTabId, isPrivate) {
        tabs.asSequence()
            .filter { it.id != selectedTabId && it.isPrivate == isPrivate && it.url != NEW_TAB_URL }
            .filter { it.url.contains(query, true) || it.title.contains(query, true) }
            .take(5).toList()
    }
    val scroll = rememberLazyListState()
    LaunchedEffect(query) {
        if (scroll.canScrollBackward) scroll.scrollToItem(0)
    }
    LazyColumn(state = scroll) {
        var index = 0
        if (clipboardUrl != null) {
            item(key = "clipboard") {
                SuggestionArrival(0, reducedMotion) {
                    ClipboardSuggestionRow(clipboardUrl, fillLabel, onNavigate, onFill)
                }
            }
            index++
        }
        val first = index++
        item(key = "input") {
            SuggestionArrival(first, reducedMotion) {
                ListItem(
                    content = { Text(if (target is AddressTarget.Web && !isSearch) target.url else input, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(stringResource(if (isSearch) R.string.suggest_search else R.string.suggest_open)) },
                    leadingContent = { Icon(if (isSearch) Icons.Rounded.Search else Icons.Outlined.Public, null) },
                    modifier = Modifier.clickable { onNavigate(input) },
                )
            }
        }
        online.forEach { suggestion ->
            val position = index++
            item(key = "online:$suggestion", contentType = "online") {
                SuggestionArrival(position, reducedMotion) {
                    ListItem(
                        content = { Text(suggestion, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(stringResource(R.string.suggest_online)) },
                        leadingContent = { Icon(Icons.Rounded.Search, null) },
                        trailingContent = { IconButton(onClick = { onFill(suggestion) }) { Icon(Icons.Rounded.NorthWest, fillLabel) } },
                        modifier = Modifier.clickable { onNavigate(engine.search(suggestion)) },
                    )
                }
            }
        }
        recent.forEach { entry ->
            val position = index++
            item(key = "history:${entry.url}", contentType = "page") {
                SuggestionArrival(position, reducedMotion) {
                    SuggestionRow(entry.title, entry.url, Icons.Outlined.History, fillLabel, { onNavigate(entry.url) }, { onFill(entry.url) })
                }
            }
        }
        bookmarks.forEach { bookmark ->
            val position = index++
            item(key = "bookmark:${bookmark.id}", contentType = "page") {
                SuggestionArrival(position, reducedMotion) {
                    SuggestionRow(bookmark.title, bookmark.url, Icons.Outlined.StarBorder, fillLabel, { onNavigate(bookmark.url) }, { onFill(bookmark.url) })
                }
            }
        }
        matchingTabs.forEach { tab ->
            val position = index++
            item(key = "tab:${tab.id}", contentType = "tab") {
                SuggestionArrival(position, reducedMotion) {
                    ListItem(
                        content = { Text(tab.title.ifBlank { AddressResolver.display(tab.url) }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(stringResource(R.string.switch_tab)) },
                        leadingContent = { Icon(Icons.AutoMirrored.Rounded.ArrowForward, null) },
                        modifier = Modifier.clickable { onSwitchTab(tab.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SuggestionRow(title: String, url: String, icon: ImageVector, fillLabel: String, onClick: () -> Unit, onFill: () -> Unit) {
    ListItem(
        content = { Text(title.ifBlank { AddressResolver.display(url) }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(url.removePrefix("https://").removePrefix("http://"), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = { Icon(icon, null) },
        trailingContent = { IconButton(onClick = onFill) { Icon(Icons.Rounded.NorthWest, fillLabel) } },
        modifier = Modifier.clickable(onClick = onClick),
    )
}
