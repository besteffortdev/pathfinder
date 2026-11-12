package com.example.pathfinder_vpn.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.example.pathfinder_vpn.core.model.FailoverGroup
import com.example.pathfinder_vpn.core.model.FailoverPolicy
import com.example.pathfinder_vpn.core.model.ProfileSource
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

interface FailoverGroupRepository {
    fun observeAll(): Flow<List<FailoverGroup>>
    suspend fun get(id: String): FailoverGroup?
    suspend fun upsert(group: FailoverGroup)
    suspend fun delete(id: String)

    /** Upserts and deletes in one transaction. */
    suspend fun applyImport(upsert: List<FailoverGroup>, delete: List<String>)
}

/**
 * Members are an ordered JSON list rather than a join table: a group may name a profile that
 * another source provides later, and a deleted profile is simply skipped at connect time.
 */
@Entity(tableName = "failover_groups")
internal data class FailoverGroupEntity(
    @PrimaryKey val id: String,
    val name: String,
    val source: String,
    val locked: Boolean,
    @ColumnInfo(name = "profile_ids_json") val profileIdsJson: String,
    @ColumnInfo(name = "policy_json") val policyJson: String,
)

@Dao
internal interface FailoverGroupDao {
    @Query("SELECT * FROM failover_groups ORDER BY name")
    fun observeAll(): Flow<List<FailoverGroupEntity>>

    @Query("SELECT * FROM failover_groups WHERE id = :id")
    suspend fun get(id: String): FailoverGroupEntity?

    @Upsert
    suspend fun upsert(groups: List<FailoverGroupEntity>)

    @Query("DELETE FROM failover_groups WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Transaction
    suspend fun applyImport(upsert: List<FailoverGroupEntity>, delete: List<String>) {
        if (delete.isNotEmpty()) delete(delete)
        if (upsert.isNotEmpty()) upsert(upsert)
    }
}

internal class RoomFailoverGroupRepository @Inject constructor(private val dao: FailoverGroupDao) : FailoverGroupRepository {
    override fun observeAll(): Flow<List<FailoverGroup>> = dao.observeAll().map { rows -> rows.map { it.toModel() } }
    override suspend fun get(id: String): FailoverGroup? = dao.get(id)?.toModel()
    override suspend fun upsert(group: FailoverGroup) = dao.upsert(listOf(group.toEntity()))
    override suspend fun delete(id: String) = dao.delete(listOf(id))
    override suspend fun applyImport(upsert: List<FailoverGroup>, delete: List<String>) =
        dao.applyImport(upsert.map { it.toEntity() }, delete)
}

private val json = Json { ignoreUnknownKeys = true }
private val ids = ListSerializer(String.serializer())

private fun FailoverGroupEntity.toModel() = FailoverGroup(
    id = id,
    name = name,
    profileIds = json.decodeFromString(ids, profileIdsJson),
    policy = json.decodeFromString(FailoverPolicy.serializer(), policyJson),
    source = ProfileSource.valueOf(source),
    locked = locked,
)

private fun FailoverGroup.toEntity() = FailoverGroupEntity(
    id = id,
    name = name,
    source = source.name,
    locked = locked,
    profileIdsJson = json.encodeToString(ids, profileIds),
    policyJson = json.encodeToString(FailoverPolicy.serializer(), policy),
)
