package com.example.pathfinder_vpn.core.database

import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

interface ProfileRepository {
    fun observeAll(): Flow<List<Profile>>
    suspend fun get(id: String): Profile?
    suspend fun upsert(profile: Profile)
    suspend fun delete(id: String)

    /** Upserts and deletes in one transaction. */
    suspend fun applyImport(upsert: List<Profile>, delete: List<String>)
}

internal class RoomProfileRepository @Inject constructor(private val dao: ProfileDao) : ProfileRepository {
    override fun observeAll(): Flow<List<Profile>> = dao.observeAll().map { rows -> rows.map { it.toModel() } }
    override suspend fun get(id: String): Profile? = dao.get(id)?.toModel()
    override suspend fun upsert(profile: Profile) = dao.upsert(profile.toEntity())
    override suspend fun delete(id: String) = dao.delete(id)
    override suspend fun applyImport(upsert: List<Profile>, delete: List<String>) =
        dao.applyImport(upsert.map { it.toEntity() }, delete)
}

private val json = Json { ignoreUnknownKeys = true }

private fun ProfileEntity.toModel() = Profile(
    id = id,
    name = name,
    protocol = Protocol.valueOf(protocol),
    source = ProfileSource.valueOf(source),
    locked = locked,
    network = json.decodeFromString(NetworkOptions.serializer(), networkJson),
    settings = json.decodeFromString(ProtocolSettings.serializer(), settingsJson),
    updatedAt = Instant.ofEpochMilli(updatedAt),
    enabled = enabled,
)

private fun Profile.toEntity() = ProfileEntity(
    id = id,
    name = name,
    protocol = protocol.name,
    source = source.name,
    locked = locked,
    networkJson = json.encodeToString(NetworkOptions.serializer(), network),
    settingsJson = json.encodeToString(ProtocolSettings.serializer(), settings),
    updatedAt = updatedAt.toEpochMilli(),
    enabled = enabled,
)
