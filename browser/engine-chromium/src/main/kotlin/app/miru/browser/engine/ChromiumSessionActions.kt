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
        fun prepareTab(record: ChromiumTabRecord)
        fun createFreshNativeTab(record: ChromiumTabRecord): MiruChromiumTab
        fun setActiveNativeTab(tab: MiruChromiumTab?)
        fun publishState(selectedTabId: String? = null, pageNeedsReload: Boolean? = null)
        fun saveSession()
    }

    fun closeAllTabs(isPrivate: Boolean) {
        closeTabs(host.tabsById.values.filter { it.isPrivate == isPrivate }.mapTo(mutableSetOf()) { it.id })
    }

    fun closeTabs(ids: Set<String>) {
        if (ids.isEmpty()) return
        val matching = host.tabsById.entries.mapIndexedNotNull { index, (id, rec) ->
            if (id in ids) index to rec else null
        }
        if (matching.isEmpty()) return
        val prevSelected = host.selectedTabId
        // Include blank tabs as well: Undo must never pop a previous close
        // just because this batch contained only new-tab pages.
        val undoEntries = matching.map { (index, rec) ->
            ChromiumSessionStore.SavedTabEntry(rec.toSavedState(), index)
        }
        host.sessionStore.recordClosedNormalTabs(undoEntries, prevSelected?.takeIf { it in ids })
        val removedIds = matching.mapTo(mutableSetOf()) { it.second.id }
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
        val toRemove = host.tabsById.values.filter { it.isPrivate }.mapTo(mutableSetOf()) { it.id }
        removeTabsAndSelectFallback(toRemove, destroyOtr = true)
    }

    private fun removeTabsAndSelectFallback(ids: Set<String>, destroyOtr: Boolean) {
        val selected = host.selectedTabId?.let(host.tabsById::get)
        val next = selected?.let { current ->
            if (current.id !in ids) current else {
                val group = host.tabsById.values.filter { it.isPrivate == current.isPrivate }
                val index = group.indexOfFirst { it.id == current.id }
                group.drop(index + 1).firstOrNull { it.id !in ids }
                    ?: group.take(index).lastOrNull { it.id !in ids }
            }
        }
        if (host.automaticNewTabId in ids) host.automaticNewTabId = null
        ids.forEach { id ->
            host.prompts.invalidateTab(id)
            host.permissions.invalidateTab(id)
            host.contextMenus.invalidateTab(id)
            host.tabsById.remove(id)?.let { rec ->
                host.sessionStore.removeThumbnail(id)
                rec.resetIcon()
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
        val nextSelected = next?.id?.takeIf(host.tabsById::containsKey)
            ?: host.tabsById.values.lastOrNull { !it.isPrivate }?.id
            ?: host.tabsById.keys.last()
        val activeRec = host.tabsById[nextSelected]
        activeRec?.let(host::prepareTab)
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
        batch.tabs.sortedBy { it.index }.forEach { entry ->
            if (existing.any { it.id == entry.state.id }) return@forEach
            val restored = ChromiumTabRecord(
                id = entry.state.id,
                isPrivate = entry.state.isPrivate,
                url = entry.state.url,
                title = entry.state.title,
                desktopMode = entry.state.desktopMode,
            )
            restored.pendingRestore = entry.state.takeIf { it.historyUrls.size > 1 }
            existing.add(entry.index.coerceIn(0, existing.size), restored)
        }
        host.tabsById.clear()
        existing.forEach { host.tabsById[it.id] = it }
        val nextSelected = batch.selectedTabId?.takeIf(host.tabsById::containsKey)
            ?: batch.tabs.lastOrNull()?.state?.id?.takeIf(host.tabsById::containsKey)
            ?: host.selectedTabId
        val selectedRec = nextSelected?.let(host.tabsById::get)
        selectedRec?.let(host::prepareTab)
        host.notifications.onPrivateTabsStateChanged(host.tabsById.values.any { it.isPrivate })
        host.publishState(selectedTabId = nextSelected, pageNeedsReload = false)
        host.permissions.syncState()
        host.setActiveNativeTab(if (selectedRec?.url == NEW_TAB_URL) null else selectedRec?.nativeTab)
        if (batch.tabs.any { !it.state.isPrivate }) host.saveSession()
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
                    onClearMemoryCaches = {
                        host.sessionStore.clearThumbnails()
                        host.publishState()
                    },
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
                withContext(Dispatchers.IO) { host.sessionStore.flush() }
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
                    rec.pendingRestore = null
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
                        rec.resetIcon()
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
