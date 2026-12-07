// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import app.miru.chromium.engine.MiruChromiumRuntime
import app.miru.chromium.engine.MiruChromiumTab
import app.miru.data.BrowsingDataClearRequest
import app.miru.data.BrowsingDataClearResult
import app.miru.data.BrowsingDataType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Owns tab closing/undo-restore stack management and `clearBrowsingData` (including `FORM_DATA`
 * atomic tab replacement without destroying private cookies) for [ChromiumEngineController].
 */
internal class ChromiumSessionActions(
    private val host: Host,
) {
    internal interface Host {
        val isInitialized: Boolean
        val tabsById: LinkedHashMap<String, ChromiumTabRecord>
        val selectedTabId: String?
        val tabBlockedCounts: MutableMap<String, Int>
        val tabBlockedLog: TabBlockedLog
        val sessionStore: ChromiumSessionStore
        val mediaManager: ChromiumMediaManager
        val prompts: ChromiumPromptsController
        val permissions: ChromiumPermissionsController
        val contextMenus: ChromiumContextMenusController
        val notifications: ChromiumNotificationsController
        var automaticNewTabId: String?
        fun ensureNativeTab(record: ChromiumTabRecord): MiruChromiumTab
        fun createFreshNativeTab(record: ChromiumTabRecord): MiruChromiumTab
        fun setActiveNativeTab(tab: MiruChromiumTab?)
        fun publishState(selectedTabId: String? = null, pageNeedsReload: Boolean? = null)
        fun saveSession()
    }

    fun closeTab(id: String) {
        val index = host.tabsById.keys.indexOf(id).takeIf { it >= 0 } ?: return
        val wasSelected = host.selectedTabId == id
        val removed = host.tabsById.remove(id) ?: return
        host.prompts.invalidateTab(id)
        host.permissions.invalidateTab(id)
        host.contextMenus.invalidateTab(id)
        if (!removed.url.equals(NEW_TAB_URL, ignoreCase = true) || removed.isPrivate) {
            host.sessionStore.recordClosedNormalTabs(
                listOf(ChromiumSessionStore.SavedTabEntry(removed.toSavedState(), index)),
                selectedTabId = removed.id.takeIf { wasSelected },
            )
        }
        host.sessionStore.removeThumbnail(id)
        removed.nativeTab?.destroy()
        removed.nativeTab = null
        host.tabBlockedCounts.remove(id)
        host.tabBlockedLog.clearTab(id)
        if (host.tabsById.isEmpty()) {
            val replacementId = UUID.randomUUID().toString()
            host.tabsById[replacementId] = ChromiumTabRecord(id = replacementId, isPrivate = false, url = NEW_TAB_URL)
            host.automaticNewTabId = replacementId
        } else if (id == host.automaticNewTabId) {
            host.automaticNewTabId = null
        }
        host.mediaManager.retainTabs(host.tabsById.keys.toSet())
        val nextSelected = if (wasSelected) host.tabsById.keys.last() else host.selectedTabId
        val activeRec = nextSelected?.let(host.tabsById::get)
        if (removed.isPrivate && host.tabsById.values.none { it.isPrivate }) {
            if (host.isInitialized) MiruChromiumRuntime.destroyOffTheRecordProfile()
        }
        host.notifications.onPrivateTabsStateChanged(host.tabsById.values.any { it.isPrivate })
        host.publishState(selectedTabId = nextSelected, pageNeedsReload = false)
        host.permissions.syncState()
        host.setActiveNativeTab(if (activeRec?.url == NEW_TAB_URL) null else activeRec?.nativeTab)
    }

    fun closeAllTabs(isPrivate: Boolean) {
        val prevSelected = host.selectedTabId
        val entries = host.tabsById.entries.mapIndexedNotNull { index, (_, rec) ->
            rec.takeIf { it.isPrivate == isPrivate && (!it.url.equals(NEW_TAB_URL, ignoreCase = true) || isPrivate) }
                ?.let { ChromiumSessionStore.SavedTabEntry(it.toSavedState(), index) }
        }
        if (entries.isNotEmpty()) {
            host.sessionStore.recordClosedNormalTabs(entries, prevSelected?.takeIf { host.tabsById[it]?.isPrivate == isPrivate })
        }
        val toRemove = host.tabsById.values.filter { it.isPrivate == isPrivate }.map { it.id }
        removeTabsAndSelectFallback(toRemove, destroyOtr = isPrivate)
    }

    fun closeTabs(ids: Set<String>) {
        if (ids.isEmpty()) return
        val matching = host.tabsById.entries.mapIndexedNotNull { index, (id, rec) ->
            if (id in ids) index to rec else null
        }
        if (matching.isEmpty()) return
        val prevSelected = host.selectedTabId
        val undoEntries = matching.mapNotNull { (index, rec) ->
            rec.takeIf { !it.url.equals(NEW_TAB_URL, ignoreCase = true) || it.isPrivate }
                ?.let { ChromiumSessionStore.SavedTabEntry(it.toSavedState(), index) }
        }
        if (undoEntries.isNotEmpty()) {
            host.sessionStore.recordClosedNormalTabs(
                undoEntries,
                selectedTabId = prevSelected?.takeIf { it in ids },
            )
        }
        val removedIds = matching.map { it.second.id }
        val removedAnyPrivate = matching.any { it.second.isPrivate }
        val remainingPrivate = host.tabsById.values.any { it.isPrivate && it.id !in ids }
        removeTabsAndSelectFallback(removedIds, destroyOtr = removedAnyPrivate && !remainingPrivate)
        if (matching.any { !it.second.isPrivate }) host.saveSession()
    }

    fun moveTab(fromId: String, toId: String) {
        if (fromId == toId) return
        val ordered = host.tabsById.values.toMutableList()
        val fromIndex = ordered.indexOfFirst { it.id == fromId }
        val toIndex = ordered.indexOfFirst { it.id == toId }
        if (fromIndex < 0 || toIndex < 0) return
        val moving = ordered[fromIndex]
        if (moving.isPrivate != ordered[toIndex].isPrivate) return
        ordered.removeAt(fromIndex)
        ordered.add(toIndex, moving)
        host.tabsById.clear()
        ordered.forEach { host.tabsById[it.id] = it }
        host.publishState()
        if (!moving.isPrivate) host.saveSession()
    }

    fun closePrivateTabsPermanently() {
        host.sessionStore.removePrivateUndoBatches()
        val toRemove = host.tabsById.values.filter { it.isPrivate }.map { it.id }
        removeTabsAndSelectFallback(toRemove, destroyOtr = true)
    }

    private fun removeTabsAndSelectFallback(ids: List<String>, destroyOtr: Boolean) {
        ids.forEach { id ->
            host.prompts.invalidateTab(id)
            host.permissions.invalidateTab(id)
            host.contextMenus.invalidateTab(id)
            host.tabsById.remove(id)?.let { rec ->
                host.sessionStore.removeThumbnail(id)
                rec.nativeTab?.destroy()
                rec.nativeTab = null
                host.tabBlockedCounts.remove(id)
                host.tabBlockedLog.clearTab(id)
            }
        }
        if (host.tabsById.isEmpty() || host.tabsById.values.all { it.isPrivate }) {
            val replacementId = UUID.randomUUID().toString()
            host.tabsById[replacementId] = ChromiumTabRecord(id = replacementId, isPrivate = false, url = NEW_TAB_URL)
            host.automaticNewTabId = replacementId
        }
        host.mediaManager.retainTabs(host.tabsById.keys.toSet())
        val nextSelected = host.selectedTabId?.takeIf(host.tabsById::containsKey)
            ?: host.tabsById.values.lastOrNull { !it.isPrivate }?.id
            ?: host.tabsById.keys.last()
        val activeRec = host.tabsById[nextSelected]
        if (destroyOtr && host.isInitialized) MiruChromiumRuntime.destroyOffTheRecordProfile()
        host.notifications.onPrivateTabsStateChanged(host.tabsById.values.any { it.isPrivate })
        host.publishState(selectedTabId = nextSelected, pageNeedsReload = false)
        host.permissions.syncState()
        host.setActiveNativeTab(if (activeRec?.url == NEW_TAB_URL) null else activeRec?.nativeTab)
    }

    fun undoClose() {
        val batch = host.sessionStore.popUndoBatch() ?: return
        val existing = host.tabsById.values.toMutableList()
        host.automaticNewTabId?.let { autoId ->
            existing.removeAll { it.id == autoId && it.url == NEW_TAB_URL }
            host.tabsById.remove(autoId)
        }
        host.automaticNewTabId = null
        val restoredStates = linkedMapOf<String, ChromiumSessionStore.SavedTabState>()
        batch.tabs.sortedBy { it.index }.forEach { entry ->
            if (existing.any { it.id == entry.state.id }) return@forEach
            val restored = ChromiumTabRecord(
                id = entry.state.id,
                isPrivate = entry.state.isPrivate,
                url = entry.state.url,
                title = entry.state.title,
                desktopMode = entry.state.desktopMode,
            )
            restoredStates[restored.id] = entry.state
            existing.add(entry.index.coerceIn(0, existing.size), restored)
        }
        host.tabsById.clear()
        existing.forEach { host.tabsById[it.id] = it }
        val nextSelected = batch.selectedTabId?.takeIf(host.tabsById::containsKey)
            ?: batch.tabs.lastOrNull()?.state?.id?.takeIf(host.tabsById::containsKey)
            ?: host.selectedTabId
        val selectedRec = nextSelected?.let(host.tabsById::get)
        if (host.isInitialized && selectedRec != null &&
            (!selectedRec.url.equals(NEW_TAB_URL, ignoreCase = true) ||
                (restoredStates[selectedRec.id]?.historyUrls?.size ?: 0) > 1)
        ) {
            val saved = restoredStates[selectedRec.id]
            val nativeTab = host.ensureNativeTab(selectedRec)
            if (selectedRec.desktopMode) nativeTab.setDesktopMode(true)
            if (saved != null && saved.historyUrls.size > 1) {
                nativeTab.restoreHistory(
                    saved.historyUrls.toTypedArray(),
                    saved.historyTitles.toTypedArray(),
                    saved.historyIndex,
                )
            } else if (!selectedRec.url.equals(NEW_TAB_URL, ignoreCase = true)) {
                nativeTab.loadUrl(selectedRec.url)
            }
        }
        host.notifications.onPrivateTabsStateChanged(host.tabsById.values.any { it.isPrivate })
        host.publishState(selectedTabId = nextSelected, pageNeedsReload = false)
        host.permissions.syncState()
        host.setActiveNativeTab(if (selectedRec?.url == NEW_TAB_URL) null else selectedRec?.nativeTab)
    }

    suspend fun clearBrowsingData(request: BrowsingDataClearRequest): BrowsingDataClearResult =
        withContext(Dispatchers.Main.immediate) {
            val selected = request.types.intersect(BrowserEngineDataTypes.ENGINE_TYPES)
            if (!request.isValid) return@withContext BrowsingDataClearResult(failed = selected)

            val nonFormTypes = selected - BrowsingDataType.FORM_DATA
            val engineResult = if (nonFormTypes.isNotEmpty()) {
                ChromiumSecurityHelper.clearBrowsingData(
                    request = request.copy(types = nonFormTypes),
                    initialized = host.isInitialized,
                    hasPrivateTabs = host.tabsById.values.any { it.isPrivate },
                    onClearMemoryCaches = { host.sessionStore.clearThumbnails() },
                    onClearSiteSettings = { host.permissions.clearAllSiteSettings { } },
                )
            } else {
                BrowsingDataClearResult()
            }
            val completed = engineResult.completed.toMutableSet()
            val failed = engineResult.failed.toMutableSet()

            if (BrowsingDataType.FORM_DATA in selected) {
                val capturedIds = host.tabsById.keys.toList()
                val capturedUrls = host.tabsById.mapValues { it.value.url }
                withContext(Dispatchers.IO) { host.sessionStore.flushForFormClear() }
                val stillMatching = host.tabsById.keys.toList() == capturedIds &&
                    capturedUrls.all { (id, url) -> host.tabsById[id]?.url == url }
                if (!stillMatching) {
                    failed += BrowsingDataType.FORM_DATA
                    return@withContext BrowsingDataClearResult(completed = completed, failed = failed)
                }
                host.tabsById.values.toList().forEach { rec ->
                    rec.attemptGeneration++
                    rec.hardGeneration++
                    rec.canGoBack = false
                    rec.canGoForward = false
                    rec.lastRecordedUrl = null
                    host.prompts.invalidateTab(rec.id)
                    host.permissions.invalidateTab(rec.id)
                    host.contextMenus.invalidateTab(rec.id)
                    if (host.isInitialized && !rec.url.equals(NEW_TAB_URL, ignoreCase = true)) {
                        // Allocate replacement WebContents before destroying the old one so any single
                        // live private tab preserves its OTR profile and HTTP-only cookie jar.
                        val replacement = host.createFreshNativeTab(rec)
                        val old = rec.nativeTab
                        rec.nativeTab = replacement
                        old?.destroy()
                        rec.title = ""
                        rec.icon = null
                        rec.loading = true
                        rec.progress = 0
                        if (rec.desktopMode) replacement.setDesktopMode(true)
                        replacement.loadUrl(rec.url)
                    }
                }
                val active = host.selectedTabId?.let(host.tabsById::get)
                host.setActiveNativeTab(if (active?.url == NEW_TAB_URL) null else active?.nativeTab)
                host.publishState(pageNeedsReload = false)
                host.saveSession()
                completed += BrowsingDataType.FORM_DATA
            }
            BrowsingDataClearResult(completed = completed, failed = failed)
        }
}
