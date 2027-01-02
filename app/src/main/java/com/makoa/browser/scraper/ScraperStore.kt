package com.makoa.browser.scraper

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
 * Scraper persistence: site configs + crawl resume state, in their
 * own database so schema changes cannot endanger bookmarks or
 * downloads. Configs/state live on-device only; export is explicit
 * user action (ConfigJson) and never includes the folder grant.
 */
@Entity(tableName = "site_configs")
data class SiteConfigRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val listingMode: String,
    val listingTemplate: String,
    val startUrl: String,
    val urlListText: String,
    val startPage: Int,
    val idRangeStart: Long,
    val idRangeEnd: Long,
    val itemPattern: String,
    val itemRegex: String,
    val itemSelector: String,
    val nextLinkSelector: String,
    val mediaRule: String,
    val mediaSelector: String,
    val mediaUrlPattern: String,
    /** Comma-separated MediaKind names. */
    val allowedKinds: String,
    val saveFolderUri: String?,
    val saveFolderName: String?,
    val filenameTemplate: String,
    val hlsQuality: String,
    val inaccessibleTimeoutSec: Int,
    val rotateEverySuccesses: Int,
    val rotateOnFailure: Boolean = true,
    val skipExisting: Boolean,
    val delayBetweenItemsSec: Int,
    val crawlMode: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    fun toConfig(): SiteConfig = SiteConfig(
        id = id,
        name = name,
        listingMode = ListingMode.fromId(listingMode),
        listingTemplate = listingTemplate,
        startUrl = startUrl,
        urlListText = urlListText,
        startPage = startPage,
        idRangeStart = idRangeStart,
        idRangeEnd = idRangeEnd,
        itemPattern = itemPattern,
        itemRegex = itemRegex,
        itemSelector = itemSelector,
        nextLinkSelector = nextLinkSelector,
        mediaRule = MediaRule.fromId(mediaRule),
        mediaSelector = mediaSelector,
        mediaUrlPattern = mediaUrlPattern,
        allowedKinds = allowedKinds.split(',')
            .mapNotNull { name ->
                MediaKind.entries.firstOrNull { it.name == name.trim() }
            }
            .toSet()
            .ifEmpty { SiteConfig.DEFAULT_KINDS },
        saveFolderUri = saveFolderUri,
        saveFolderName = saveFolderName,
        filenameTemplate = filenameTemplate,
        hlsQuality = HlsQualityRule.fromId(hlsQuality),
        inaccessibleTimeoutSec = inaccessibleTimeoutSec,
        rotateEverySuccesses = rotateEverySuccesses,
        rotateOnFailure = rotateOnFailure,
        skipExisting = skipExisting,
        delayBetweenItemsSec = delayBetweenItemsSec,
        crawlMode = CrawlMode.fromId(crawlMode),
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
    )

    companion object {
        fun from(config: SiteConfig): SiteConfigRecord = SiteConfigRecord(
            id = config.id,
            name = config.name.trim(),
            listingMode = config.listingMode.id,
            listingTemplate = config.listingTemplate.trim(),
            startUrl = config.startUrl.trim(),
            urlListText = config.urlListText,
            startPage = config.startPage,
            idRangeStart = config.idRangeStart,
            idRangeEnd = config.idRangeEnd,
            itemPattern = config.itemPattern.trim(),
            itemRegex = config.itemRegex.trim(),
            itemSelector = config.itemSelector.trim(),
            nextLinkSelector = config.nextLinkSelector.trim(),
            mediaRule = config.mediaRule.id,
            mediaSelector = config.mediaSelector.trim(),
            mediaUrlPattern = config.mediaUrlPattern.trim(),
            allowedKinds = config.allowedKinds.joinToString(",") { it.name },
            saveFolderUri = config.saveFolderUri,
            saveFolderName = config.saveFolderName,
            filenameTemplate = config.filenameTemplate.trim(),
            hlsQuality = config.hlsQuality.id,
            inaccessibleTimeoutSec = config.inaccessibleTimeoutSec,
            rotateEverySuccesses = config.rotateEverySuccesses,
            rotateOnFailure = config.rotateOnFailure,
            skipExisting = config.skipExisting,
            delayBetweenItemsSec = config.delayBetweenItemsSec,
            crawlMode = config.crawlMode.id,
            createdAtMs = config.createdAtMs,
            updatedAtMs = System.currentTimeMillis(),
        )
    }
}

@Entity(tableName = "crawl_resume")
data class CrawlResumeRecord(
    @PrimaryKey val configId: Long,
    val nextPage: Int,
    val nextListingUrl: String?,
    /** Pending items as JSON array of {"id","url"} (on-device only). */
    val pendingItemsJson: String,
    val itemIndexInListing: Int,
    val itemTotalInListing: Int,
    val nextIdValue: Long,
    val urlListIndex: Int,
    val saved: Int,
    val skippedExisting: Int,
    val inaccessible: Int,
    val failed: Int,
    val rotations: Int,
    val successesSinceRotation: Int,
    val updatedAtMs: Long,
) {
    fun toState(): CrawlResumeState = CrawlResumeState(
        configId = configId,
        nextPage = nextPage,
        nextListingUrl = nextListingUrl,
        pendingItems = decodePending(pendingItemsJson),
        itemIndexInListing = itemIndexInListing,
        itemTotalInListing = itemTotalInListing,
        nextIdValue = nextIdValue,
        urlListIndex = urlListIndex,
        saved = saved,
        skippedExisting = skippedExisting,
        inaccessible = inaccessible,
        failed = failed,
        rotations = rotations,
        successesSinceRotation = successesSinceRotation,
        updatedAtMs = updatedAtMs,
    )

    companion object {
        fun from(state: CrawlResumeState): CrawlResumeRecord =
            CrawlResumeRecord(
                configId = state.configId,
                nextPage = state.nextPage,
                nextListingUrl = state.nextListingUrl,
                pendingItemsJson = MiniJson.write(
                    state.pendingItems.map {
                        linkedMapOf<String, Any?>(
                            "id" to it.id,
                            "url" to it.url,
                            "text" to it.text,
                        )
                    },
                ),
                itemIndexInListing = state.itemIndexInListing,
                itemTotalInListing = state.itemTotalInListing,
                nextIdValue = state.nextIdValue,
                urlListIndex = state.urlListIndex,
                saved = state.saved,
                skippedExisting = state.skippedExisting,
                inaccessible = state.inaccessible,
                failed = state.failed,
                rotations = state.rotations,
                successesSinceRotation = state.successesSinceRotation,
                updatedAtMs = System.currentTimeMillis(),
            )

        private fun decodePending(json: String): List<ItemLink> {
            val parsed = runCatching { MiniJson.parse(json) }.getOrNull()
                as? List<*> ?: return emptyList()
            return parsed.mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: return@mapNotNull null
                val id = map["id"] as? String ?: return@mapNotNull null
                val url = map["url"] as? String ?: return@mapNotNull null
                ItemLink(url = url, id = id, text = map["text"] as? String ?: "")
            }
        }
    }
}

@Dao
interface SiteConfigDao {
    @Query("SELECT * FROM site_configs ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<SiteConfigRecord>>

    @Query("SELECT * FROM site_configs WHERE id = :id")
    suspend fun byId(id: Long): SiteConfigRecord?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: SiteConfigRecord): Long

    @Update
    suspend fun update(record: SiteConfigRecord)

    @Query("DELETE FROM site_configs WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface CrawlResumeDao {
    @Query("SELECT * FROM crawl_resume WHERE configId = :configId")
    suspend fun byConfig(configId: Long): CrawlResumeRecord?

    @Query("SELECT * FROM crawl_resume")
    fun observeAll(): Flow<List<CrawlResumeRecord>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: CrawlResumeRecord)

    @Query("DELETE FROM crawl_resume WHERE configId = :configId")
    suspend fun delete(configId: Long)
}

@Database(
    entities = [SiteConfigRecord::class, CrawlResumeRecord::class],
    version = 2,
    exportSchema = false,
)
abstract class ScraperDatabase : RoomDatabase() {
    abstract fun siteConfigDao(): SiteConfigDao
    abstract fun crawlResumeDao(): CrawlResumeDao

    companion object {
        @Volatile
        private var instance: ScraperDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE site_configs ADD COLUMN " +
                        "rotateOnFailure INTEGER NOT NULL DEFAULT 1",
                )
            }
        }

        fun get(context: Context): ScraperDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ScraperDatabase::class.java,
                    "makoa-scraper.db",
                ).addMigrations(MIGRATION_1_2)
                    .build().also { instance = it }
            }
    }
}

class ScraperRepository(
    private val configDao: SiteConfigDao,
    private val resumeDao: CrawlResumeDao,
) {
    fun observeConfigs(): Flow<List<SiteConfig>> =
        configDao.observeAll().let { flow ->
            kotlinx.coroutines.flow.flow {
                flow.collect { records ->
                    emit(records.map { it.toConfig() })
                }
            }
        }

    fun observeResumeStates(): Flow<List<CrawlResumeState>> =
        kotlinx.coroutines.flow.flow {
            resumeDao.observeAll().collect { records ->
                emit(records.map { it.toState() })
            }
        }

    suspend fun configById(id: Long): SiteConfig? =
        configDao.byId(id)?.toConfig()

    /** Validates then inserts/updates. Returns saved config or errors. */
    suspend fun save(config: SiteConfig): Result<SiteConfig> {
        val errors = SiteConfigValidator.validate(config)
        if (errors.isNotEmpty()) {
            return Result.failure(
                IllegalArgumentException(errors.joinToString("; ")),
            )
        }
        val record = SiteConfigRecord.from(config)
        return if (config.id == 0L) {
            val id = configDao.insert(record)
            Result.success(config.copy(id = id))
        } else {
            configDao.update(record)
            Result.success(config)
        }
    }

    suspend fun duplicate(config: SiteConfig): Result<SiteConfig> =
        save(
            config.copy(
                id = 0,
                name = (config.name + " copy").take(
                    SiteConfigValidator.MAX_NAME_LENGTH,
                ),
                createdAtMs = System.currentTimeMillis(),
            ),
        )

    suspend fun delete(config: SiteConfig) {
        configDao.delete(config.id)
        resumeDao.delete(config.id)
    }

    suspend fun resumeState(configId: Long): CrawlResumeState? =
        resumeDao.byConfig(configId)?.toState()

    suspend fun persistResume(state: CrawlResumeState?) {
        if (state == null) return
        resumeDao.upsert(CrawlResumeRecord.from(state))
    }

    suspend fun clearResume(configId: Long) = resumeDao.delete(configId)
}
