package com.makoa.browser.userscripts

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
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Userscript persistence in its own database: scripts, per-script
 * GM storage, approved native permissions/connect hosts, cached
 * @require/@resource bodies, and per-script console entries.
 * Everything is on-device only; nothing here is ever logged to
 * files (script source/console may contain URLs — redaction rule).
 */

data class InstalledScript(
    val id: Long = 0,
    val metadata: UserscriptMetadata,
    val source: String,
    val sourceSha256: String,
    val enabled: Boolean = true,
    /** Where it came from: "editor", "import", or an install URL. */
    val origin: String = "editor",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    /**
     * Stored source no longer matches its pinned hash. Lazy:
     * hashed once per instance, not on every state emission
     * (Phase 5 perf audit).
     */
    val hashMismatch: Boolean by lazy {
        ScriptHash.sha256Hex(source) != sourceSha256
    }
}

@Entity(tableName = "userscripts")
data class UserscriptRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val identityKey: String,
    val name: String,
    val namespace: String,
    val version: String,
    val description: String,
    /** Full source; metadata is re-parsed from it, never trusted
     *  from a separate column that could drift. */
    val source: String,
    val sourceSha256: String,
    val enabled: Boolean,
    val origin: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    fun toScript(): InstalledScript? {
        val metadata = UserscriptMetadataParser.parse(source).metadata
            ?: return null
        return InstalledScript(
            id = id,
            metadata = metadata,
            source = source,
            sourceSha256 = sourceSha256,
            enabled = enabled,
            origin = origin,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
        )
    }

    companion object {
        fun from(script: InstalledScript): UserscriptRecord =
            UserscriptRecord(
                id = script.id,
                identityKey = script.metadata.identityKey,
                name = script.metadata.name,
                namespace = script.metadata.namespace,
                version = script.metadata.version,
                description = script.metadata.description,
                source = script.source,
                sourceSha256 = script.sourceSha256,
                enabled = script.enabled,
                origin = script.origin,
                createdAtMs = script.createdAtMs,
                updatedAtMs = System.currentTimeMillis(),
            )
    }
}

/** One GM storage value. Values are JSON text, per script. */
@Entity(tableName = "script_storage", primaryKeys = ["scriptId", "key"])
data class ScriptStorageRecord(
    val scriptId: Long,
    val key: String,
    /** JSON-encoded value (string/number/bool/null/object/array). */
    val valueJson: String,
    val updatedAtMs: Long,
)

/** Approved native permission or connect host for one script. */
@Entity(
    tableName = "script_permissions",
    primaryKeys = ["scriptId", "permission"],
)
data class ScriptPermissionRecord(
    val scriptId: Long,
    /** ScriptPermission id, or "connect:<host>". */
    val permission: String,
    val approvedAtMs: Long,
)

/** Cached @require/@resource body, hash-pinned at install time. */
@Entity(
    tableName = "script_requires",
    primaryKeys = ["scriptId", "url", "isResource"],
)
data class ScriptRequireRecord(
    val scriptId: Long,
    val url: String,
    val name: String,
    val sha256: String,
    val sizeBytes: Int,
    val body: String,
    val isResource: Boolean,
) {
    fun toCached(): CachedRequire = CachedRequire(
        url = url,
        name = name,
        sha256 = sha256,
        sizeBytes = sizeBytes,
        body = body,
        isResource = isResource,
    )

    companion object {
        fun from(scriptId: Long, require: CachedRequire) =
            ScriptRequireRecord(
                scriptId = scriptId,
                url = require.url,
                name = require.name,
                sha256 = require.sha256,
                sizeBytes = require.sizeBytes,
                body = require.body,
                isResource = require.isResource,
            )
    }
}

@Entity(tableName = "script_console")
data class ScriptConsoleRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val scriptId: Long,
    val level: String,
    val message: String,
    val createdAtMs: Long,
)

data class ScriptConsoleEntry(
    val id: Long,
    val scriptId: Long,
    val level: String,
    val message: String,
    val createdAtMs: Long,
)

@Dao
interface UserscriptDao {
    @Query("SELECT * FROM userscripts ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<UserscriptRecord>>

    @Query("SELECT * FROM userscripts WHERE id = :id")
    suspend fun byId(id: Long): UserscriptRecord?

    @Query("SELECT * FROM userscripts WHERE identityKey = :key")
    suspend fun byIdentity(key: String): UserscriptRecord?

    @Insert
    suspend fun insert(record: UserscriptRecord): Long

    @Update
    suspend fun update(record: UserscriptRecord)

    @Query("DELETE FROM userscripts WHERE id = :id")
    suspend fun delete(id: Long)

    @Query(
        "UPDATE userscripts SET enabled = :enabled, " +
            "updatedAtMs = :now WHERE id = :id",
    )
    suspend fun setEnabled(id: Long, enabled: Boolean, now: Long)
}

@Dao
interface ScriptStorageDao {
    @Query("SELECT * FROM script_storage WHERE scriptId = :scriptId")
    suspend fun allFor(scriptId: Long): List<ScriptStorageRecord>

    @Query(
        "SELECT * FROM script_storage WHERE scriptId = :scriptId " +
            "ORDER BY key",
    )
    fun observeFor(scriptId: Long): Flow<List<ScriptStorageRecord>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: ScriptStorageRecord)

    @Query(
        "DELETE FROM script_storage WHERE scriptId = :scriptId " +
            "AND key = :key",
    )
    suspend fun delete(scriptId: Long, key: String)

    @Query("DELETE FROM script_storage WHERE scriptId = :scriptId")
    suspend fun deleteAllFor(scriptId: Long)
}

@Dao
interface ScriptPermissionDao {
    @Query(
        "SELECT * FROM script_permissions WHERE scriptId = :scriptId",
    )
    suspend fun allFor(scriptId: Long): List<ScriptPermissionRecord>

    @Query(
        "SELECT * FROM script_permissions WHERE scriptId = :scriptId",
    )
    fun observeFor(scriptId: Long): Flow<List<ScriptPermissionRecord>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: ScriptPermissionRecord)

    @Query(
        "DELETE FROM script_permissions WHERE scriptId = :scriptId " +
            "AND permission = :permission",
    )
    suspend fun delete(scriptId: Long, permission: String)

    @Query("DELETE FROM script_permissions WHERE scriptId = :scriptId")
    suspend fun deleteAllFor(scriptId: Long)
}

@Dao
interface ScriptRequireDao {
    @Query("SELECT * FROM script_requires WHERE scriptId = :scriptId")
    suspend fun allFor(scriptId: Long): List<ScriptRequireRecord>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(records: List<ScriptRequireRecord>)

    @Query("DELETE FROM script_requires WHERE scriptId = :scriptId")
    suspend fun deleteAllFor(scriptId: Long)
}

@Dao
interface ScriptConsoleDao {
    @Query(
        "SELECT * FROM script_console WHERE scriptId = :scriptId " +
            "ORDER BY createdAtMs DESC, id DESC LIMIT 500",
    )
    fun observeFor(scriptId: Long): Flow<List<ScriptConsoleRecord>>

    @Insert
    suspend fun insert(record: ScriptConsoleRecord)

    @Query("DELETE FROM script_console WHERE scriptId = :scriptId")
    suspend fun deleteAllFor(scriptId: Long)

    @Query(
        "DELETE FROM script_console WHERE scriptId = :scriptId AND " +
            "id NOT IN (SELECT id FROM script_console " +
            "WHERE scriptId = :scriptId ORDER BY id DESC LIMIT 500)",
    )
    suspend fun trim(scriptId: Long)
}

@Database(
    entities = [
        UserscriptRecord::class,
        ScriptStorageRecord::class,
        ScriptPermissionRecord::class,
        ScriptRequireRecord::class,
        ScriptConsoleRecord::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class UserscriptDatabase : RoomDatabase() {
    abstract fun scriptDao(): UserscriptDao
    abstract fun storageDao(): ScriptStorageDao
    abstract fun permissionDao(): ScriptPermissionDao
    abstract fun requireDao(): ScriptRequireDao
    abstract fun consoleDao(): ScriptConsoleDao

    companion object {
        @Volatile
        private var instance: UserscriptDatabase? = null

        fun get(context: Context): UserscriptDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    UserscriptDatabase::class.java,
                    "makoa-userscripts.db",
                ).build().also { instance = it }
            }
    }
}

class UserscriptRepository(
    private val scriptDao: UserscriptDao,
    private val storageDao: ScriptStorageDao,
    private val permissionDao: ScriptPermissionDao,
    private val requireDao: ScriptRequireDao,
    private val consoleDao: ScriptConsoleDao,
) {
    fun observeScripts(): Flow<List<InstalledScript>> = flow {
        scriptDao.observeAll().collect { records ->
            emit(records.mapNotNull { it.toScript() })
        }
    }

    suspend fun scriptById(id: Long): InstalledScript? =
        scriptDao.byId(id)?.toScript()

    suspend fun scriptByIdentity(key: String): InstalledScript? =
        scriptDao.byIdentity(key)?.toScript()

    /**
     * Saves a script plus its cached requires atomically enough
     * for a single-user app: script row first, then requires
     * replaced wholesale so a removed @require cannot linger.
     */
    suspend fun save(
        script: InstalledScript,
        requires: List<CachedRequire>,
    ): Result<InstalledScript> {
        val parsed = UserscriptMetadataParser.parse(script.source)
        if (!parsed.isValid) {
            return Result.failure(
                IllegalArgumentException(
                    parsed.errors.joinToString("; ") {
                        "Line ${it.line}: ${it.message}"
                    },
                ),
            )
        }
        val record = UserscriptRecord.from(script)
        val id = if (script.id == 0L) {
            scriptDao.insert(record)
        } else {
            scriptDao.update(record)
            script.id
        }
        requireDao.deleteAllFor(id)
        if (requires.isNotEmpty()) {
            requireDao.upsertAll(
                requires.map { ScriptRequireRecord.from(id, it) },
            )
        }
        return Result.success(script.copy(id = id))
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) =
        scriptDao.setEnabled(id, enabled, System.currentTimeMillis())

    /** Deletes script and everything it owns. */
    suspend fun delete(id: Long) {
        storageDao.deleteAllFor(id)
        permissionDao.deleteAllFor(id)
        requireDao.deleteAllFor(id)
        consoleDao.deleteAllFor(id)
        scriptDao.delete(id)
    }

    suspend fun requiresFor(id: Long): List<CachedRequire> =
        requireDao.allFor(id).map { it.toCached() }

    // --- GM storage (strictly per script) ---

    suspend fun storageSnapshot(id: Long): Map<String, String> =
        storageDao.allFor(id).associate { it.key to it.valueJson }

    fun observeStorage(id: Long): Flow<List<ScriptStorageRecord>> =
        storageDao.observeFor(id)

    suspend fun setValue(id: Long, key: String, valueJson: String) {
        require(key.length <= 512) { "Storage key too long" }
        require(
            valueJson.toByteArray(Charsets.UTF_8).size <=
                UserscriptMetadataParser.MAX_VALUE_BYTES,
        ) { "Storage value too large" }
        storageDao.upsert(
            ScriptStorageRecord(
                scriptId = id,
                key = key,
                valueJson = valueJson,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun deleteValue(id: Long, key: String) =
        storageDao.delete(id, key)

    suspend fun clearStorage(id: Long) = storageDao.deleteAllFor(id)

    // --- Permissions ---

    suspend fun approvedPermissions(id: Long): Set<ScriptPermission> =
        permissionDao.allFor(id)
            .mapNotNull { ScriptPermission.fromId(it.permission) }
            .toSet()

    suspend fun approvedConnectHosts(id: Long): Set<String> =
        permissionDao.allFor(id)
            .map { it.permission }
            .filter { it.startsWith("connect:") }
            .map { it.removePrefix("connect:") }
            .toSet()

    fun observePermissionRecords(
        id: Long,
    ): Flow<List<ScriptPermissionRecord>> = permissionDao.observeFor(id)

    suspend fun approvePermission(id: Long, permission: String) {
        permissionDao.upsert(
            ScriptPermissionRecord(
                scriptId = id,
                permission = permission,
                approvedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun revokePermission(id: Long, permission: String) =
        permissionDao.delete(id, permission)

    // --- Console ---

    fun observeConsole(id: Long): Flow<List<ScriptConsoleEntry>> =
        flow {
            consoleDao.observeFor(id).collect { records ->
                emit(
                    records.map {
                        ScriptConsoleEntry(
                            id = it.id,
                            scriptId = it.scriptId,
                            level = it.level,
                            message = it.message,
                            createdAtMs = it.createdAtMs,
                        )
                    },
                )
            }
        }

    suspend fun appendConsole(id: Long, level: String, message: String) {
        consoleDao.insert(
            ScriptConsoleRecord(
                scriptId = id,
                level = level.take(16),
                message = message.take(4_000),
                createdAtMs = System.currentTimeMillis(),
            ),
        )
        consoleDao.trim(id)
    }

    suspend fun clearConsole(id: Long) = consoleDao.deleteAllFor(id)
}
