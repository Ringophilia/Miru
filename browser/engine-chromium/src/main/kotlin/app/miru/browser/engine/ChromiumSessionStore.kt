// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import android.graphics.Bitmap
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import app.miru.common.replaceAtomically
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Atomic non-private tab session persistence, bounded in-memory `undoClose` history,
 * and an 8 MiB memory-only thumbnail cache for the Chromium backend.
 * Private tabs, history stacks, and credentials never touch disk.
 */
internal class ChromiumSessionStore(private val sessionFile: File) {
    internal data class SavedTabState(
        val id: String,
        val url: String,
        val title: String,
        val desktopMode: Boolean,
        val isPrivate: Boolean = false,
        val historyUrls: List<String> = emptyList(),
        val historyTitles: List<String> = emptyList(),
        val historyIndex: Int = -1,
    )

    internal data class SessionSnapshot(
        val tabs: List<SavedTabState>,
        val selectedTabId: String?,
    )

    internal data class ClosedTabBatch(
        val tabs: List<SavedTabEntry>,
        val selectedTabId: String?,
    )

    internal data class SavedTabEntry(
        val state: SavedTabState,
        val index: Int,
    )

    private val writeLock = Any()
    private val pending = AtomicReference<SessionSnapshot?>()
    private var persisted: SessionSnapshot? = null
    private val undoStack = ArrayDeque<ClosedTabBatch>()
    private val thumbnails = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    fun putThumbnail(tabId: String, bitmap: Bitmap) {
        thumbnails.put(tabId, bitmap)
    }

    fun getThumbnail(tabId: String): Bitmap? = thumbnails.get(tabId)

    // Publishing all tabs must not promote every cached preview to most-recently-used.
    fun thumbnailSnapshot(): Map<String, Bitmap> = thumbnails.snapshot()

    fun removeThumbnail(tabId: String) {
        thumbnails.remove(tabId)
    }

    fun retainThumbnails(activeIds: Set<String>) {
        thumbnails.snapshot().keys.forEach { key ->
            if (key !in activeIds) thumbnails.remove(key)
        }
    }

    fun clearThumbnails() {
        thumbnails.evictAll()
    }

    fun recordClosedNormalTabs(entries: List<SavedTabEntry>, selectedTabId: String?) {
        if (entries.isEmpty()) return
        synchronized(undoStack) {
            while (undoStack.size >= MAX_UNDO_BATCHES) {
                undoStack.removeFirst()
            }
            undoStack.addLast(ClosedTabBatch(tabs = entries, selectedTabId = selectedTabId))
        }
    }

    fun popUndoBatch(): ClosedTabBatch? = synchronized(undoStack) {
        if (undoStack.isEmpty()) null else undoStack.removeLast()
    }

    fun removePrivateUndoBatches() = synchronized(undoStack) {
        val remaining = undoStack.mapNotNull { batch ->
            val kept = batch.tabs.filterNot { it.state.isPrivate }
            if (kept.isEmpty()) null else ClosedTabBatch(
                tabs = kept,
                selectedTabId = batch.selectedTabId?.takeIf { id -> kept.any { it.state.id == id } },
            )
        }
        undoStack.clear()
        undoStack.addAll(remaining)
    }

    fun clearUndo() = synchronized(undoStack) { undoStack.clear() }

    /** Replace a queued snapshot. Only the first caller has to dispatch a disk task. */
    fun enqueue(tabs: List<SavedTabState>, selectedTabId: String?): Boolean {
        val normal = tabs.filterNot { it.isPrivate }
        val selected = selectedTabId?.takeIf { id -> normal.any { it.id == id } }
        return pending.getAndSet(SessionSnapshot(normal, selected)) == null
    }

    /** Take the latest value *inside* the disk lock, even if IO tasks start out of order. */
    fun flush() = synchronized(writeLock) {
        val snapshot = pending.getAndSet(null) ?: return@synchronized
        if (persisted == snapshot && sessionFile.isFile) return@synchronized
        val json = JSONObject().apply {
            put("version", 1)
            put("selectedTabId", snapshot.selectedTabId.orEmpty())
            val arr = JSONArray()
            snapshot.tabs.forEach { tab ->
                arr.put(
                    JSONObject().apply {
                        put("id", tab.id)
                        put("url", tab.url)
                        put("title", tab.title)
                        put("desktopMode", tab.desktopMode)
                    },
                )
            }
            put("tabs", arr)
        }
        try {
            sessionFile.replaceAtomically { it.write(json.toString().toByteArray(Charsets.UTF_8)) }
            persisted = snapshot
        } catch (_: java.io.IOException) {
            // Retain the last good session. The next save can retry even if its state is unchanged.
            persisted = null
        }
    }

    fun load(): SessionSnapshot? = synchronized(writeLock) {
        if (!sessionFile.isFile || sessionFile.length() !in 1L..MAX_SESSION_BYTES) return@synchronized null
        return@synchronized runCatching {
            val root = JSONObject(sessionFile.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("tabs") ?: return@runCatching null
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val url = obj.optString("url").trim()
                    if (id.isEmpty() || url.isEmpty()) continue
                    add(
                        SavedTabState(
                            id = id,
                            url = url,
                            title = obj.optString("title"),
                            desktopMode = obj.optBoolean("desktopMode", false),
                        ),
                    )
                }
            }
            if (list.isEmpty()) null else SessionSnapshot(
                tabs = list,
                selectedTabId = root.optString("selectedTabId").takeIf { it.isNotBlank() },
            )
        }.getOrNull()
    }

    private companion object {
        const val MAX_UNDO_BATCHES = 10
        const val MAX_SESSION_BYTES = 2L * 1024L * 1024L
    }
}
