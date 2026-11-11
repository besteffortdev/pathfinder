package com.example.pathfinder_vpn.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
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
}

// Tables still to come with their phases: failover_groups, failover_group_members,
// firewall_rules, import_history, secrets.
@Database(entities = [ProfileEntity::class], version = 1)
internal abstract class AppDatabase : RoomDatabase() {
    abstract fun profileDao(): ProfileDao
}
