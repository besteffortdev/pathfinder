package com.example.pathfinder_vpn.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import com.example.pathfinder_vpn.core.model.ConnectionEvent
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface ConnectionHistoryRepository {
    /** Newest first, capped at the last [CONNECTION_HISTORY_LIMIT] events. */
    fun observeRecent(): Flow<List<ConnectionEvent>>

    /** Newest first. */
    suspend fun recent(limit: Int = CONNECTION_HISTORY_LIMIT): List<ConnectionEvent>

    suspend fun add(event: ConnectionEvent)

    suspend fun clear()
}

const val CONNECTION_HISTORY_LIMIT = 500

@Entity(tableName = "connection_events")
internal data class ConnectionEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val kind: String,
    @ColumnInfo(name = "profile_name") val profileName: String?,
    val target: String?,
    val detail: String?,
)

@Dao
internal interface ConnectionEventDao {
    @Query("SELECT * FROM connection_events ORDER BY at DESC, id DESC LIMIT $CONNECTION_HISTORY_LIMIT")
    fun observeRecent(): Flow<List<ConnectionEventEntity>>

    @Query("SELECT * FROM connection_events ORDER BY at DESC, id DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<ConnectionEventEntity>

    @Insert
    suspend fun insert(event: ConnectionEventEntity)

    @Query("DELETE FROM connection_events WHERE id NOT IN (SELECT id FROM connection_events ORDER BY at DESC, id DESC LIMIT $CONNECTION_HISTORY_LIMIT)")
    suspend fun trim()

    @Query("DELETE FROM connection_events")
    suspend fun clear()
}

internal class RoomConnectionHistoryRepository @Inject constructor(private val dao: ConnectionEventDao) : ConnectionHistoryRepository {
    override fun observeRecent() = dao.observeRecent().map { rows -> rows.map { it.toModel() } }

    override suspend fun recent(limit: Int) = dao.recent(limit).map { it.toModel() }

    override suspend fun add(event: ConnectionEvent) {
        dao.insert(
            ConnectionEventEntity(
                at = event.at.toEpochMilli(),
                kind = event.kind.name,
                profileName = event.profileName,
                target = event.target,
                detail = event.detail,
            ),
        )
        dao.trim()
    }

    override suspend fun clear() = dao.clear()
}

private fun ConnectionEventEntity.toModel() = ConnectionEvent(
    at = Instant.ofEpochMilli(at),
    kind = ConnectionEvent.Kind.entries.firstOrNull { it.name == kind } ?: ConnectionEvent.Kind.RULE,
    profileName = profileName,
    target = target,
    detail = detail,
    id = id,
)
