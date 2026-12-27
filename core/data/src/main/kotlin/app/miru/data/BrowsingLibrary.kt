// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

package app.miru.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.miru.nativecore.MiruNativeCore
import app.miru.nativecore.NativeHistoryEntry
import app.miru.nativecore.RustOmniboxIndex
import java.io.Closeable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** One row per address; a revisit refreshes its time, title and count. */
data class HistoryEntry(val url: String, val title: String, val lastVisited: Long, val visitCount: Int = 1)

const val MOBILE_BOOKMARKS_FOLDER_ID = 1L
private const val HISTORY_BATCH_SIZE = 512

data class BookmarkFolder(val id: Long, val parentId: Long?, val title: String)

data class Bookmark(
    val id: Long,
    val url: String,
    val title: String,
    val created: Long,
    val folderId: Long = MOBILE_BOOKMARKS_FOLDER_ID,
)

/**
 * Local history and bookmarks. The engine must not record visits from private sessions.
 * Nothing here is synced or uploaded.
 */
class BrowsingLibrary(context: Context, name: String? = "library.db") : Closeable {
    private val helper = LibraryDatabase(context.applicationContext, name)
    private val db: SQLiteDatabase get() = helper.writableDatabase

    val history = History()
    val bookmarks = Bookmarks()

    override fun close() {
        history.closeNativeIndex()
        helper.close()
    }

    private suspend fun <T> read(block: SQLiteDatabase.() -> T): T = withContext(Dispatchers.IO) { db.block() }

    inner class History {
        private val historyVersion = MutableStateFlow(0)
        private val indexLock = Any()
        private val indexDispatcher = Dispatchers.IO.limitedParallelism(1)
        private var nativeIndex: RustOmniboxIndex? = null
        private var nativeClosed = false

        private suspend fun write(block: SQLiteDatabase.() -> Unit) = mutate(block)

        // A cold index snapshot and a visit must never overlap between the SQLite
        // commit and the native update. Otherwise the first search can count it twice.
        // Serialize *before* taking the monitor. Cancelled keystrokes can leave
        // the queue without tying up additional IO threads behind a cold build.
        private suspend fun <T> indexed(block: SQLiteDatabase.() -> T): T = withContext(indexDispatcher) {
            synchronized(indexLock) { db.block() }
        }

        private suspend fun <T> mutate(block: SQLiteDatabase.() -> T): T = indexed {
            block().also { historyVersion.update { it + 1 } }
        }

        internal fun closeNativeIndex() {
            synchronized(indexLock) {
                nativeClosed = true
                releaseIndexLocked()
            }
        }

        /** SQLite remains authoritative. Search will rebuild on the next non-blank query. */
        suspend fun releaseSearchIndex() = withContext(indexDispatcher) {
            synchronized(indexLock) { releaseIndexLocked() }
        }

        private fun releaseIndexLocked() {
            nativeIndex?.close()
            nativeIndex = null
        }

        private fun ensureNativeIndexLocked(db: SQLiteDatabase): RustOmniboxIndex? {
            if (nativeClosed) return null
            nativeIndex?.let { return it }
            if (!MiruNativeCore.isAvailable) return null
            val index = runCatching { RustOmniboxIndex() }.getOrNull() ?: return null
            runCatching {
                // Bound both the JVM row list and the JSON crossing JNI. Do not
                // expose a partially populated index to concurrent searches.
                db.query("history", null, null, null, null, null, "last_visited DESC").use { cursor ->
                    do {
                        val batch = cursor.mapHistory(::NativeHistoryEntry, HISTORY_BATCH_SIZE)
                        index.restoreEntries(batch)
                    } while (batch.size == HISTORY_BATCH_SIZE)
                }
            }.onFailure {
                index.close()
                return null
            }
            nativeIndex = index
            return index
        }

        /** Recent first; a blank query lists everything. */
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        fun observe(query: String = "", limit: Int = 500): Flow<List<HistoryEntry>> =
            historyVersion.mapLatest { search(query, limit) }.flowOn(Dispatchers.IO)

        suspend fun search(query: String, limit: Int): List<HistoryEntry> = indexed {
            // SQLite indexes last_visited. Opening History need not build a full text index.
            val index = if (query.isBlank()) nativeIndex else ensureNativeIndexLocked(this)
            if (index != null) return@indexed index.search(query, limit).map { it.toHistoryEntry() }
            val (where, args) = matching(query)
            query("history", null, where, args, null, null, "last_visited DESC", limit.toString()).use { it.historyEntries() }
        }

        /** Address bar matches: prefix host matches rank before frequent and recent pages. */
        suspend fun suggest(query: String, limit: Int = 3): List<HistoryEntry> = indexed {
            val index = ensureNativeIndexLocked(this)
            if (index != null) return@indexed index.suggest(query, limit).map { it.toHistoryEntry() }
            val (where, args) = matching(query)
            val prefix = query.trim().removePrefix("https://").removePrefix("http://").removePrefix("www.").likeEscaped() + "%"
            rawQuery(
                "SELECT * FROM history WHERE $where ORDER BY " +
                    "(url LIKE ? ESCAPE '\\' OR url LIKE ? ESCAPE '\\' OR url LIKE ? ESCAPE '\\') DESC, visit_count DESC, last_visited DESC LIMIT $limit",
                args + arrayOf("https://$prefix", "https://www.$prefix", "http://$prefix"),
            ).use { it.historyEntries() }
        }

        // UPSERT needs SQLite 3.24 (API 30); minSdk 26 ships 3.18.
        suspend fun recordVisit(url: String, now: Long = System.currentTimeMillis(), title: String = "") = write {
            transaction {
                val id = insertWithOnConflict("history", null, ContentValues().apply {
                    put("url", url)
                    put("title", title)
                    put("last_visited", now)
                }, SQLiteDatabase.CONFLICT_IGNORE)
                if (id == -1L) {
                    execSQL(
                        "UPDATE history SET last_visited = ?, visit_count = visit_count + 1, " +
                            "title = COALESCE(NULLIF(?, ''), title) WHERE url = ?",
                        arrayOf<Any>(now, title, url),
                    )
                }
            }
            nativeIndex?.recordVisit(url, title, now)
        }

        suspend fun updateTitle(url: String, title: String) = write {
            update("history", ContentValues().apply { put("title", title) }, "url = ?", arrayOf(url))
            nativeIndex?.updateTitle(url, title)
        }

        suspend fun visited(urls: List<String>): List<Boolean> = read {
            val found = mutableSetOf<String>()
            urls.chunked(500).forEach { batch ->
                query("history", arrayOf("url"), "url IN (${batch.joinToString { "?" }})", batch.toTypedArray(), null, null, null).use {
                    while (it.moveToNext()) found += it.getString(0)
                }
            }
            urls.map { it in found }
        }

        suspend fun allUrls(limit: Int = 5_000): List<String> = read {
            query("history", arrayOf("url"), null, null, null, null, "last_visited DESC", limit.toString()).use {
                buildList { while (it.moveToNext()) add(it.getString(0)) }
            }
        }

        suspend fun delete(url: String) = write {
            delete("history", "url = ?", arrayOf(url))
            nativeIndex?.deleteUrl(url)
        }

        /** Reinserts entries removed by [delete] or [clear] for undo. */
        suspend fun restore(entries: List<HistoryEntry>) = write {
            transaction {
                entries.forEach { entry ->
                    insertWithOnConflict("history", null, ContentValues().apply {
                        put("url", entry.url); put("title", entry.title)
                        put("last_visited", entry.lastVisited); put("visit_count", entry.visitCount)
                    }, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            nativeIndex?.let { index ->
                entries.asSequence().map { NativeHistoryEntry(it.url, it.title, it.lastVisited, it.visitCount) }
                    .chunked(HISTORY_BATCH_SIZE).forEach(index::restoreEntries)
            }
        }

        /** Take the undo snapshot and delete exactly those visits in one transaction. */
        suspend fun clear(since: Long = 0L, keepForUndo: Boolean = true): List<HistoryEntry> = mutate {
            val args = arrayOf(since.toString())
            val removed = transaction {
                val rows = if (keepForUndo) {
                    query("history", null, "last_visited >= ?", args, null, null, "last_visited DESC").use { it.historyEntries() }
                } else emptyList()
                delete("history", "last_visited >= ?", args)
                rows
            }
            nativeIndex?.clearSince(since)
            removed
        }

        private fun NativeHistoryEntry.toHistoryEntry() = HistoryEntry(url, title, lastVisited, visitCount)
    }

    inner class Bookmarks {
        private val version = MutableStateFlow(0)

        private suspend fun write(block: SQLiteDatabase.() -> Unit) = mutate(block)

        private suspend fun <T> mutate(block: SQLiteDatabase.() -> T): T = withContext(Dispatchers.IO) {
            db.block().also { version.update { current -> current + 1 } }
        }

        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        fun observe(query: String = "", folderId: Long? = null): Flow<List<Bookmark>> =
            version.mapLatest { search(query, folderId = folderId) }.flowOn(Dispatchers.IO)

        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        fun observeFolders(): Flow<List<BookmarkFolder>> = version.mapLatest { folders() }.flowOn(Dispatchers.IO)

        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        fun isBookmarked(url: String): Flow<Boolean> = version.mapLatest { find(url) != null }.flowOn(Dispatchers.IO)

        suspend fun search(query: String, limit: Int = 1_000, folderId: Long? = null): List<Bookmark> = read {
            val (match, args) = matching(query)
            val where = if (folderId == null) match else "$match AND folder_id = ?"
            val bindings = if (folderId == null) args else args + folderId.toString()
            query("bookmarks", null, where, bindings, null, null, "created DESC, id DESC", limit.toString()).use { it.bookmarks() }
        }

        suspend fun find(url: String): Bookmark? = read {
            query("bookmarks", null, "url = ?", arrayOf(url), null, null, null).use { it.bookmarks().firstOrNull() }
        }

        suspend fun add(url: String, title: String, created: Long = System.currentTimeMillis()) = write {
            insertWithOnConflict("bookmarks", null, ContentValues().apply {
                put("url", url); put("title", title); put("created", created)
            }, SQLiteDatabase.CONFLICT_IGNORE)
        }

        suspend fun update(id: Long, title: String, url: String, folderId: Long? = null) = write {
            transaction {
                updateWithOnConflict("bookmarks", ContentValues().apply {
                    put("title", title)
                    put("url", url)
                    if (folderId != null) put("folder_id", existingBookmarkFolder(folderId))
                }, "id = ?", arrayOf(id.toString()), SQLiteDatabase.CONFLICT_IGNORE)
            }
        }

        suspend fun remove(url: String) = write { delete("bookmarks", "url = ?", arrayOf(url)) }

        /** Undo keeps the original location, or uses the mobile folder if it was removed. */
        suspend fun restore(bookmark: Bookmark) = write {
            transaction {
                insertWithOnConflict("bookmarks", null, ContentValues().apply {
                    put("url", bookmark.url)
                    put("title", bookmark.title)
                    put("created", bookmark.created)
                    put("folder_id", existingBookmarkFolder(bookmark.folderId))
                }, SQLiteDatabase.CONFLICT_IGNORE)
            }
        }

        suspend fun folders(): List<BookmarkFolder> = read {
            query("bookmark_folders", null, null, null, null, null, "title COLLATE NOCASE, id").use { cursor ->
                val id = cursor.getColumnIndexOrThrow("id")
                val parent = cursor.getColumnIndexOrThrow("parent_id")
                val title = cursor.getColumnIndexOrThrow("title")
                buildList {
                    while (cursor.moveToNext()) {
                        val parentId = if (cursor.isNull(parent)) null else cursor.getLong(parent)
                        add(BookmarkFolder(cursor.getLong(id), parentId, cursor.getString(title)))
                    }
                }
            }
        }

        suspend fun createFolder(title: String, parentId: Long = MOBILE_BOOKMARKS_FOLDER_ID): Long = mutate {
            transaction {
                insertOrThrow("bookmark_folders", null, ContentValues().apply {
                    put("title", checkedFolderTitle(title))
                    put("parent_id", existingBookmarkFolder(parentId))
                })
            }
        }

        suspend fun renameFolder(id: Long, title: String) = write {
            if (id == MOBILE_BOOKMARKS_FOLDER_ID) return@write
            update("bookmark_folders", ContentValues().apply { put("title", checkedFolderTitle(title)) }, "id = ?", arrayOf(id.toString()))
        }

        suspend fun moveFolder(id: Long, parentId: Long) = write {
            if (id == MOBILE_BOOKMARKS_FOLDER_ID) return@write
            execSQL(
                """WITH RECURSIVE descendants(id) AS (
                    SELECT id FROM bookmark_folders WHERE id = ?
                    UNION ALL SELECT f.id FROM bookmark_folders f JOIN descendants d ON f.parent_id = d.id
                ) UPDATE bookmark_folders SET parent_id = ? WHERE id = ?
                    AND EXISTS (SELECT 1 FROM bookmark_folders WHERE id = ?)
                    AND NOT EXISTS (SELECT 1 FROM descendants WHERE id = ?)""".trimIndent(),
                arrayOf<Any>(id, parentId, id, parentId, parentId),
            )
        }

        /** Removing a folder promotes its contents to its parent in a single transaction. */
        suspend fun removeFolder(id: Long) = write {
            if (id == MOBILE_BOOKMARKS_FOLDER_ID) return@write
            transaction {
                val key = arrayOf(id.toString())
                val parentId = query("bookmark_folders", arrayOf("parent_id"), "id = ?", key, null, null, null).use {
                    if (it.moveToFirst()) it.getLong(0) else return@transaction
                }
                update("bookmarks", ContentValues().apply { put("folder_id", parentId) }, "folder_id = ?", key)
                update("bookmark_folders", ContentValues().apply { put("parent_id", parentId) }, "parent_id = ?", key)
                delete("bookmark_folders", "id = ?", key)
            }
        }

        private fun checkedFolderTitle(title: String): String = title.trim().also { require(it.isNotEmpty()) }

        private fun SQLiteDatabase.existingBookmarkFolder(id: Long): Long =
            query("bookmark_folders", arrayOf("id"), "id = ?", arrayOf(id.toString()), null, null, null).use {
                if (it.moveToFirst()) id else MOBILE_BOOKMARKS_FOLDER_ID
            }
    }

    private fun <T> SQLiteDatabase.transaction(block: SQLiteDatabase.() -> T): T {
        beginTransaction()
        try {
            return block().also { setTransactionSuccessful() }
        } finally {
            endTransaction()
        }
    }

    private fun matching(query: String): Pair<String, Array<String>> {
        val value = query.trim()
        if (value.isEmpty()) return "1 = 1" to emptyArray()
        val pattern = "%${value.likeEscaped()}%"
        return "(url LIKE ? ESCAPE '\\' OR title LIKE ? ESCAPE '\\')" to arrayOf(pattern, pattern)
    }

    private fun String.likeEscaped() = replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun Cursor.historyEntries(): List<HistoryEntry> = mapHistory(::HistoryEntry)

    private inline fun <T> Cursor.mapHistory(
        row: (String, String, Long, Int) -> T,
        limit: Int = Int.MAX_VALUE,
    ): List<T> = buildList {
        val url = getColumnIndexOrThrow("url"); val title = getColumnIndexOrThrow("title")
        val visited = getColumnIndexOrThrow("last_visited"); val count = getColumnIndexOrThrow("visit_count")
        while (size < limit && moveToNext()) {
            add(row(getString(url), getString(title).orEmpty(), getLong(visited), getInt(count)))
        }
    }

    private fun Cursor.bookmarks(): List<Bookmark> = buildList {
        val id = getColumnIndexOrThrow("id"); val url = getColumnIndexOrThrow("url")
        val title = getColumnIndexOrThrow("title"); val created = getColumnIndexOrThrow("created")
        val folder = getColumnIndexOrThrow("folder_id")
        while (moveToNext()) add(Bookmark(getLong(id), getString(url), getString(title).orEmpty(), getLong(created), getLong(folder)))
    }
}

/** A null [name] keeps the database in memory (tests). */
private class LibraryDatabase(context: Context, name: String?) : SQLiteOpenHelper(context, name, null, 2) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        if (databaseName != null) db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE history(url TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL DEFAULT '', last_visited INTEGER NOT NULL, visit_count INTEGER NOT NULL DEFAULT 1)")
        db.execSQL("CREATE INDEX history_last_visited ON history(last_visited)")
        createBookmarkTables(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE bookmarks RENAME TO bookmarks_v1")
            createBookmarkTables(db)
            db.execSQL("INSERT INTO bookmarks(id, url, title, created) SELECT id, url, title, created FROM bookmarks_v1")
            db.execSQL("DROP TABLE bookmarks_v1")
        }
    }

    private fun createBookmarkTables(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE bookmark_folders(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            parent_id INTEGER REFERENCES bookmark_folders(id),
            title TEXT NOT NULL,
            CHECK ((id = $MOBILE_BOOKMARKS_FOLDER_ID) = (parent_id IS NULL)))""".trimIndent())
        db.execSQL("INSERT INTO bookmark_folders(id, title) VALUES ($MOBILE_BOOKMARKS_FOLDER_ID, '')")
        db.execSQL("CREATE INDEX bookmark_folders_parent ON bookmark_folders(parent_id)")
        db.execSQL("""CREATE TABLE bookmarks(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            url TEXT NOT NULL UNIQUE,
            title TEXT NOT NULL DEFAULT '',
            created INTEGER NOT NULL,
            folder_id INTEGER NOT NULL DEFAULT $MOBILE_BOOKMARKS_FOLDER_ID REFERENCES bookmark_folders(id))""".trimIndent())
        db.execSQL("CREATE INDEX bookmarks_folder ON bookmarks(folder_id)")
    }
}
