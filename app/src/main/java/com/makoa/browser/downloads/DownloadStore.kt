package com.makoa.browser.downloads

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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.Update
import com.makoa.browser.media.MediaKind
import kotlinx.coroutines.flow.Flow

/**
 * Download records. Separate database from bookmarks so schema
 * changes here can never endanger them. Records are the download
 * list only — user-clearable, and never browsing history (no page
 * URLs are stored; page title is kept for display only).
 */
@Entity(tableName = "downloads")
data class DownloadRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val kind: String,
    val fileName: String,
    val status: String = DownloadStatus.QUEUED.name,
    val bytesDownloaded: Long = 0,
    val totalBytes: Long = -1,
    val segmentsDone: Int = 0,
    val segmentsTotal: Int = 0,
    val error: String? = null,
    val note: String? = null,
    val savedUri: String? = null,
    val mimeType: String? = null,
    val pageTitle: String? = null,
    val variantUri: String? = null,
    /** Partial-file path inside app-private storage, while resumable. */
    val partialPath: String? = null,
    /** Scraper: keep [fileName] exactly (extension may adjust). */
    val exactFileName: Boolean = false,
    /** Per-download SAF folder override (scraper config folder). */
    val safFolderUri: String? = null,
    /** HLS quality rule id (scraper); null = highest. */
    val hlsQuality: String? = null,
    /** Scraper origin key "configId:itemId" for dedupe/resume. */
    val originKey: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val completedAtMs: Long = 0,
    /** Higher runs sooner (manual tap / Start now). */
    val queuePriority: Long = 0,
) {
    fun toItem(speedBytesPerSec: Long = 0): DownloadItem = DownloadItem(
        id = id,
        url = url,
        kind = runCatching { MediaKind.valueOf(kind) }.getOrDefault(MediaKind.UNKNOWN),
        fileName = fileName,
        status = DownloadStatus.fromName(status),
        bytesDownloaded = bytesDownloaded,
        totalBytes = totalBytes,
        segmentsDone = segmentsDone,
        segmentsTotal = segmentsTotal,
        speedBytesPerSec = speedBytesPerSec,
        error = error,
        note = note,
        savedUri = savedUri,
        mimeType = mimeType,
        pageTitle = pageTitle,
        variantUri = variantUri,
        createdAtMs = createdAtMs,
        completedAtMs = completedAtMs,
        queuePriority = queuePriority,
    )
}

fun DownloadItem.toRecord(partialPath: String? = null): DownloadRecord =
    DownloadRecord(
        id = id,
        url = url,
        kind = kind.name,
        fileName = fileName,
        status = status.name,
        bytesDownloaded = bytesDownloaded,
        totalBytes = totalBytes,
        segmentsDone = segmentsDone,
        segmentsTotal = segmentsTotal,
        error = error,
        note = note,
        savedUri = savedUri,
        mimeType = mimeType,
        pageTitle = pageTitle,
        variantUri = variantUri,
        partialPath = partialPath,
        createdAtMs = createdAtMs,
        completedAtMs = completedAtMs,
        queuePriority = queuePriority,
    )

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<DownloadRecord>>

    @Query("SELECT * FROM downloads ORDER BY createdAtMs DESC")
    suspend fun all(): List<DownloadRecord>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun byId(id: Long): DownloadRecord?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: DownloadRecord): Long

    @Update
    suspend fun update(record: DownloadRecord)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun delete(id: Long)

    @Query(
        "SELECT * FROM downloads WHERE originKey = :originKey " +
            "ORDER BY createdAtMs DESC LIMIT 1",
    )
    suspend fun latestByOrigin(originKey: String): DownloadRecord?

    @Query(
        "DELETE FROM downloads WHERE status IN ('COMPLETED','FAILED','CANCELED')",
    )
    suspend fun clearFinished()
}

@Database(entities = [DownloadRecord::class], version = 3, exportSchema = false)
abstract class DownloadDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao

    companion object {
        @Volatile
        private var instance: DownloadDatabase? = null

        /** Phase 3 scraper columns; existing records keep defaults. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN " +
                        "exactFileName INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN safFolderUri TEXT",
                )
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN hlsQuality TEXT",
                )
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN originKey TEXT",
                )
            }
        }

        /** v1.0.3 queue priority; existing records keep FIFO order. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN " +
                        "queuePriority INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        fun get(context: Context): DownloadDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    DownloadDatabase::class.java,
                    "makoa-downloads.db",
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build().also { instance = it }
            }
    }
}
