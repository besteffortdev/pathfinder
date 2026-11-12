package com.example.pathfinder_vpn.core.database

import com.example.pathfinder_vpn.core.model.ImportRecord
import com.example.pathfinder_vpn.core.model.ImportStatus
import com.example.pathfinder_vpn.core.model.ProfileSource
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

    /** The hash of the last import from [source] that changed anything, fully or in part. */
    suspend fun lastImportedSha(source: ProfileSource): String?

    suspend fun add(record: ImportRecord): ImportRecord
}

internal class RoomImportHistoryRepository @Inject constructor(private val dao: ImportHistoryDao) : ImportHistoryRepository {
    override fun observeRecent() = dao.observeRecent().map { rows -> rows.map { it.toModel() } }

    override suspend fun lastImportedSha(source: ProfileSource) = dao.lastImportedSha(source.name)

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
    source = ProfileSource.entries.firstOrNull { it.name == source } ?: ProfileSource.FILE_IMPORT,
    sha256 = sha256,
    importedAt = Instant.ofEpochMilli(importedAt),
    status = ImportStatus.entries.firstOrNull { it.name == status } ?: ImportStatus.FAILED,
    profilesImported = profilesImported,
    profilesUnchanged = profilesUnchanged,
    profilesRemoved = profilesRemoved,
    groupsChanged = groupsChanged,
    groupsRemoved = groupsRemoved,
    errors = Json.decodeFromString(messages, errorsJson),
    warnings = Json.decodeFromString(messages, warningsJson),
)

private fun ImportRecord.toEntity() = ImportHistoryEntity(
    fileName = fileName,
    source = source.name,
    sha256 = sha256,
    importedAt = importedAt.toEpochMilli(),
    status = status.name,
    profilesImported = profilesImported,
    profilesUnchanged = profilesUnchanged,
    profilesRemoved = profilesRemoved,
    groupsChanged = groupsChanged,
    groupsRemoved = groupsRemoved,
    errorsJson = Json.encodeToString(messages, errors),
    warningsJson = Json.encodeToString(messages, warnings),
)
