package com.example.pathfinder_vpn.core.database

import com.example.pathfinder_vpn.core.model.ImportRecord
import com.example.pathfinder_vpn.core.model.ImportStatus
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

interface ImportHistoryRepository {
    /** Newest first, capped at the last 100 imports. */
    fun observeRecent(): Flow<List<ImportRecord>>

    /** True when a file with this hash was imported before, fully or in part. */
    suspend fun hasImported(sha256: String): Boolean

    suspend fun add(record: ImportRecord): ImportRecord
}

internal class RoomImportHistoryRepository @Inject constructor(private val dao: ImportHistoryDao) : ImportHistoryRepository {
    override fun observeRecent() = dao.observeRecent().map { rows -> rows.map { it.toModel() } }

    override suspend fun hasImported(sha256: String) = dao.hasImported(sha256)

    override suspend fun add(record: ImportRecord): ImportRecord {
        val id = dao.insert(record.toEntity())
        dao.trim()
        return record.copy(id = id)
    }
}

private val messages = ListSerializer(String.serializer())

private fun ImportHistoryEntity.toModel() = ImportRecord(
    id = id,
    fileName = fileName,
    sha256 = sha256,
    importedAt = Instant.ofEpochMilli(importedAt),
    status = ImportStatus.entries.firstOrNull { it.name == status } ?: ImportStatus.FAILED,
    profilesImported = profilesImported,
    profilesUnchanged = profilesUnchanged,
    profilesRemoved = profilesRemoved,
    errors = Json.decodeFromString(messages, errorsJson),
    warnings = Json.decodeFromString(messages, warningsJson),
)

private fun ImportRecord.toEntity() = ImportHistoryEntity(
    fileName = fileName,
    sha256 = sha256,
    importedAt = importedAt.toEpochMilli(),
    status = status.name,
    profilesImported = profilesImported,
    profilesUnchanged = profilesUnchanged,
    profilesRemoved = profilesRemoved,
    errorsJson = Json.encodeToString(messages, errors),
    warningsJson = Json.encodeToString(messages, warnings),
)
