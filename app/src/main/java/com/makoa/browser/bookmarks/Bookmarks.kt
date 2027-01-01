package com.makoa.browser.bookmarks

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/**
 * Bookmarks persist by design. Other feature records also
 * persist on-device (download list, scraper configs/resume,
 * scripts/storage/console, bridge lines) — see
 * docs/LEAK_AUDIT.md retention table. Browsing history and
 * tabs never persist.
 * There is deliberately no history entity/table anywhere in this
 * database (spec: no history, bookmarks allowed).
 */
@Entity(tableName = "bookmarks")
data class Bookmark(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val url: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<Bookmark>>

    @Query("SELECT * FROM bookmarks ORDER BY createdAtMs DESC")
    suspend fun all(): List<Bookmark>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(bookmark: Bookmark): Long

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT COUNT(*) FROM bookmarks WHERE url = :url")
    suspend fun countForUrl(url: String): Int
}

@Database(entities = [Bookmark::class], version = 1, exportSchema = false)
abstract class MakoaDatabase : RoomDatabase() {
    abstract fun bookmarkDao(): BookmarkDao

    companion object {
        @Volatile
        private var instance: MakoaDatabase? = null

        fun get(context: Context): MakoaDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MakoaDatabase::class.java,
                    "makoa.db",
                ).build().also { instance = it }
            }
    }
}

class BookmarkRepository(private val dao: BookmarkDao) {

    fun observeAll(): Flow<List<Bookmark>> = dao.observeAll()

    /** Adds a bookmark; blank/about: URLs are rejected. Returns id or -1. */
    suspend fun add(title: String, url: String): Long {
        val cleanUrl = url.trim()
        if (!isBookmarkable(cleanUrl)) return -1L
        val cleanTitle = title.trim().ifEmpty { hostOf(cleanUrl) }
        return dao.insert(Bookmark(title = cleanTitle, url = cleanUrl))
    }

    suspend fun delete(bookmark: Bookmark) = dao.delete(bookmark.id)

    suspend fun isBookmarked(url: String): Boolean =
        dao.countForUrl(url.trim()) > 0

    companion object {
        fun isBookmarkable(url: String): Boolean {
            val trimmed = url.trim()
            return trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true)
        }

        fun hostOf(url: String): String =
            url.substringAfter("://", url)
                .substringBefore('/').substringBefore(':')
                .ifEmpty { url }
    }
}
