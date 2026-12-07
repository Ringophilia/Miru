// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.player

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Entity(tableName = "playback_progress")
data class PlaybackProgress(
    @PrimaryKey val key: String,
    val position: Long,
    val duration: Long,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "") val title: String = "",
    @ColumnInfo(defaultValue = "") val pageUrl: String = "",
    @ColumnInfo(defaultValue = "") val offlineId: String = "",
)

@Dao
interface PlaybackProgressDao {
    @Query("SELECT * FROM playback_progress WHERE `key` = :key") suspend fun get(key: String): PlaybackProgress?
    @Query(
        "SELECT * FROM playback_progress " +
            "WHERE position > 5000 AND duration > position + 15000 " +
            "AND (pageUrl != '' OR offlineId != '') " +
            "ORDER BY updatedAt DESC LIMIT :limit",
    )
    fun observeContinueWatching(limit: Int = 12): Flow<List<PlaybackProgress>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(progress: PlaybackProgress)
    @Query("DELETE FROM playback_progress WHERE `key` = :key") suspend fun delete(key: String)
    @Query("SELECT `key` FROM playback_progress") suspend fun allKeys(): List<String>
    @Query("DELETE FROM playback_progress WHERE `key` NOT IN (SELECT `key` FROM playback_progress ORDER BY updatedAt DESC LIMIT 1000)") suspend fun prune()
    @Query("DELETE FROM playback_progress") suspend fun clear()
    @Query("DELETE FROM playback_progress WHERE updatedAt >= :since") suspend fun clearSince(since: Long)
}

@Database(entities = [PlaybackProgress::class], version = 2, exportSchema = true)
abstract class PlaybackHistory : RoomDatabase() {
    abstract fun progress(): PlaybackProgressDao
    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playback_progress ADD COLUMN title TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE playback_progress ADD COLUMN pageUrl TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE playback_progress ADD COLUMN offlineId TEXT NOT NULL DEFAULT ''")
            }
        }
        @Volatile private var instance: PlaybackHistory? = null
        fun get(context: Context): PlaybackHistory = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, PlaybackHistory::class.java, "miru-playback.db")
                .addMigrations(MIGRATION_1_2)
                .build()
                .also { instance = it }
        }
    }
}

/** Public cross-module projection for NTP Continue Watching cards (never exposes raw stream URLs or credentials). */
data class ContinueWatchingRecord(
    val key: String,
    val title: String,
    val pageUrl: String,
    val offlineId: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    val thumbnailPath: String?,
)

/** App-level clearing and Continue Watching bridge; keeps Room's database type internal to :feature:player. */
object PlaybackData {
    fun observeContinueWatching(context: Context, limit: Int = 12): Flow<List<ContinueWatchingRecord>> {
        val app = context.applicationContext
        return PlaybackHistory.get(app).progress().observeContinueWatching(limit).map { rows ->
            rows.map { row ->
                ContinueWatchingRecord(
                    key = row.key,
                    title = row.title,
                    pageUrl = row.pageUrl,
                    offlineId = row.offlineId,
                    positionMs = row.position,
                    durationMs = row.duration,
                    updatedAt = row.updatedAt,
                    thumbnailPath = ContinueWatchingThumbnails.existingPath(app, row.key),
                )
            }
        }.flowOn(Dispatchers.IO)
    }

    suspend fun removeContinueWatching(context: Context, key: String): PlaybackProgress? = withContext(Dispatchers.IO) {
        val dao = PlaybackHistory.get(context).progress()
        val existing = dao.get(key)
        dao.delete(key)
        existing
    }

    suspend fun restoreContinueWatching(context: Context, snapshot: PlaybackProgress) = withContext(Dispatchers.IO) {
        PlaybackHistory.get(context).progress().put(snapshot)
    }

    suspend fun purgeContinueWatchingThumbnail(context: Context, key: String) = withContext(Dispatchers.IO) {
        ContinueWatchingThumbnails.delete(context, key)
    }

    suspend fun clearProgress(context: Context, since: Long = 0L) = withContext(Dispatchers.IO) {
        val dao = PlaybackHistory.get(context).progress()
        if (since <= 0L) {
            dao.clear()
            ContinueWatchingThumbnails.clearAll(context)
        } else {
            dao.clearSince(since)
            ContinueWatchingThumbnails.pruneExcept(context, dao.allKeys().toSet())
        }
    }
}
