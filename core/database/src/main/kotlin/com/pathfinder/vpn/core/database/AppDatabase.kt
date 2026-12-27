package com.pathfinder.vpn.core.database

import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "profiles")
internal data class ProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val protocol: String,
    val source: String,
    val locked: Boolean,
    @ColumnInfo(name = "network_json") val networkJson: String,
    @ColumnInfo(name = "settings_json") val settingsJson: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(defaultValue = "1") val enabled: Boolean,
)

@Dao
internal interface ProfileDao {
    @Query("SELECT * FROM profiles ORDER BY name")
    fun observeAll(): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles WHERE id = :id")
    suspend fun get(id: String): ProfileEntity?

    @Upsert
    suspend fun upsert(profile: ProfileEntity)

    @Query("DELETE FROM profiles WHERE id = :id")
    suspend fun delete(id: String)

    @Upsert
    suspend fun upsertAll(profiles: List<ProfileEntity>)

    @Query("DELETE FROM profiles WHERE id IN (:ids)")
    suspend fun deleteAll(ids: List<String>)

    @Transaction
    suspend fun applyImport(upsert: List<ProfileEntity>, delete: List<String>) {
        if (delete.isNotEmpty()) deleteAll(delete)
        if (upsert.isNotEmpty()) upsertAll(upsert)
    }
}

@Entity(tableName = "import_history", indices = [Index("sha256")])
internal data class ImportHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "file_name") val fileName: String,
    @ColumnInfo(defaultValue = "FILE_IMPORT") val source: String,
    val sha256: String,
    @ColumnInfo(name = "imported_at") val importedAt: Long,
    val status: String,
    @ColumnInfo(name = "profiles_imported") val profilesImported: Int,
    @ColumnInfo(name = "profiles_unchanged") val profilesUnchanged: Int,
    @ColumnInfo(name = "profiles_removed") val profilesRemoved: Int,
    @ColumnInfo(name = "groups_changed", defaultValue = "0") val groupsChanged: Int,
    @ColumnInfo(name = "groups_removed", defaultValue = "0") val groupsRemoved: Int,
    @ColumnInfo(name = "errors_json") val errorsJson: String,
    @ColumnInfo(name = "warnings_json") val warningsJson: String,
)

@Dao
internal interface ImportHistoryDao {
    @Query("SELECT * FROM import_history ORDER BY imported_at DESC, id DESC LIMIT $HISTORY_LIMIT")
    fun observeRecent(): Flow<List<ImportHistoryEntity>>

    /** The hash of the last file from [source] that changed anything (fully or in part). */
    @Query("SELECT sha256 FROM import_history WHERE source = :source AND status IN ('SUCCESS', 'PARTIAL') ORDER BY imported_at DESC, id DESC LIMIT 1")
    suspend fun lastImportedSha(source: String): String?

    @Insert
    suspend fun insert(entry: ImportHistoryEntity): Long

    @Query("DELETE FROM import_history WHERE id NOT IN (SELECT id FROM import_history ORDER BY imported_at DESC, id DESC LIMIT $HISTORY_LIMIT)")
    suspend fun trim()
}

internal const val HISTORY_LIMIT = 100

// Secrets live in core/secrets, not here.
@Database(
    entities = [
        ProfileEntity::class, ImportHistoryEntity::class, FailoverGroupEntity::class, FirewallRuleEntity::class,
        ConnectionEventEntity::class,
    ],
    version = 8,
    autoMigrations = [
        AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7),
        AutoMigration(from = 7, to = 8),
    ],
)
internal abstract class AppDatabase : RoomDatabase() {
    abstract fun profileDao(): ProfileDao
    abstract fun importHistoryDao(): ImportHistoryDao
    abstract fun failoverGroupDao(): FailoverGroupDao
    abstract fun firewallRuleDao(): FirewallRuleDao
    abstract fun connectionEventDao(): ConnectionEventDao
}
