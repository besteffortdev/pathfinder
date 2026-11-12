package com.example.pathfinder_vpn.config.importer

import com.example.pathfinder_vpn.config.format.ImportMode
import com.example.pathfinder_vpn.config.format.ParsedProvisioning
import com.example.pathfinder_vpn.config.format.ProfileDraft
import com.example.pathfinder_vpn.config.format.ProvisioningParser
import com.example.pathfinder_vpn.core.database.ImportHistoryRepository
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.ImportRecord
import com.example.pathfinder_vpn.core.model.ImportStatus
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.model.secretRefs
import com.example.pathfinder_vpn.core.model.label
import com.example.pathfinder_vpn.core.secrets.SecretStore
import com.example.pathfinder_vpn.tunnel.api.EngineRegistry
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.security.MessageDigest
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Where the import stores the default connect target. */
fun interface DefaultProfileStore {
    suspend fun setDefaultProfile(profileId: String)
}

/** The managed allowed_protocols policy, bound by config/managed. */
fun interface ProtocolPolicy {
    fun allows(protocol: Protocol): Boolean
}

/**
 * Provisioning file -> profiles and secrets (design section 8, steps 1-4 and 6). Moving or
 * deleting the file afterwards is the caller's job, since that depends on how it was read.
 *
 * Sources rank managed config > file import, and neither ever touches a profile created on the
 * device. A managed payload is the desired state of the managed profiles: always replace mode.
 */
@Singleton
class ImportPipeline @Inject internal constructor(
    private val profiles: ProfileRepository,
    private val history: ImportHistoryRepository,
    private val secrets: SecretStore,
    private val defaults: DefaultProfileStore,
    private val protocols: ProtocolPolicy,
    private val connection: ConnectionManager,
    private val engines: EngineRegistry,
) {
    private val mutex = Mutex()

    /** [recordDuplicate] false: an unchanged re-delivery (managed config at every app start) leaves no history entry. */
    suspend fun import(
        fileName: String,
        bytes: ByteArray,
        source: ProfileSource = ProfileSource.FILE_IMPORT,
        recordDuplicate: Boolean = true,
    ): ImportRecord =
        mutex.withLock {
            val base = ImportRecord(
                fileName = fileName,
                source = source,
                sha256 = sha256(bytes),
                importedAt = Instant.now(),
                status = ImportStatus.FAILED,
            )
            // Only the last import counts: after A then B, A again must apply A.
            val record = when {
                history.lastImportedSha(source) == base.sha256 ->
                    base.copy(status = ImportStatus.DUPLICATE, warnings = listOf("Same content as the last import, so nothing changed"))
                else -> ProvisioningParser.parse(bytes.decodeToString(), source, base.importedAt).fold(
                    onSuccess = { apply(it, source, base) },
                    onFailure = { base.copy(errors = listOf(it.message ?: "The file could not be read")) },
                )
            }
            if (record.status == ImportStatus.DUPLICATE && !recordDuplicate) record else history.add(record)
        }

    /** Records a file that never reached the parser (too large, unreadable). */
    suspend fun reject(fileName: String, reason: String, source: ProfileSource = ProfileSource.FILE_IMPORT): ImportRecord =
        history.add(
            ImportRecord(
                fileName = fileName, source = source, sha256 = "", importedAt = Instant.now(),
                status = ImportStatus.FAILED, errors = listOf(reason),
            ),
        )

    /** Removes every profile [source] created, e.g. when the MDM clears the payload. Null when there were none. */
    suspend fun removeAll(source: ProfileSource, label: String): ImportRecord? = mutex.withLock {
        val gone = profiles.observeAll().first().filter { it.source == source }
        if (gone.isEmpty()) return@withLock null
        profiles.applyImport(emptyList(), gone.map { it.id })
        gone.flatMap { it.settings.secretRefs() }.forEach { secrets.delete(it) }
        reconnectIfAffected(emptySet(), gone.map { it.id }.toSet())
        history.add(
            ImportRecord(
                fileName = label, source = source, sha256 = "", importedAt = Instant.now(),
                status = ImportStatus.SUCCESS, profilesRemoved = gone.size,
            ),
        )
    }

    private suspend fun apply(parsed: ParsedProvisioning, source: ProfileSource, base: ImportRecord): ImportRecord {
        val errors = parsed.errors.toMutableList()
        val warnings = parsed.warnings.toMutableList()
        val existing = profiles.observeAll().first().associateBy { it.id }
        val managed = source == ProfileSource.MANAGED_CONFIG

        val accepted = parsed.profiles
            .map { if (managed) it.copy(profile = it.profile.copy(locked = true)) else it }
            .filter { draft ->
                val id = draft.profile.id
                val problem = conflict(existing[id], source)
                    ?: "${draft.profile.protocol.label()} is not allowed by your organization".takeUnless { protocols.allows(draft.profile.protocol) }
                if (problem != null) errors += "Profile '$id': $problem"
                problem == null
            }
        val (unchanged, changed) = accepted.partition { draft -> existing[draft.profile.id]?.let { sameAs(it, draft) } == true }
        val removed = if (managed || parsed.mode == ImportMode.REPLACE) {
            existing.values.filter { it.source == source && it.id !in parsed.mentionedIds }
        } else {
            emptyList()
        }
        changed.map { it.profile.protocol }.distinct().filter { it !in engines.protocols }.forEach {
            warnings += "${it.label()} profiles were saved but cannot connect yet: this version has no ${it.label()} engine"
        }

        val written = mutableListOf<SecretRef>()
        try {
            changed.forEach { draft -> draft.secrets.forEach { (ref, value) -> secrets.put(ref, value); written += ref } }
            profiles.applyImport(changed.map { it.profile }, removed.map { it.id })
        } catch (e: CancellationException) {
            withContext(NonCancellable) { written.forEach { secrets.delete(it) } }
            throw e
        } catch (e: Exception) {
            written.forEach { secrets.delete(it) }
            return base.copy(errors = errors + "The profiles could not be saved: ${e.message}", warnings = warnings)
        }
        // The replaced and removed profiles' old secrets are no longer referenced.
        (changed.mapNotNull { existing[it.profile.id] } + removed).flatMap { it.settings.secretRefs() }.forEach { secrets.delete(it) }

        parsed.defaultProfileId?.let { id ->
            val known = accepted.any { it.profile.id == id } || existing[id]?.takeIf { it !in removed } != null
            if (known) defaults.setDefaultProfile(id) else warnings += "settings.defaultConnectTarget: there is no profile '$id'"
        }
        reconnectIfAffected(changed.map { it.profile.id }.toSet(), removed.map { it.id }.toSet())

        val status = when {
            errors.isEmpty() -> ImportStatus.SUCCESS
            accepted.isEmpty() && removed.isEmpty() -> ImportStatus.FAILED
            else -> ImportStatus.PARTIAL
        }
        return base.copy(
            status = status,
            profilesImported = changed.size,
            profilesUnchanged = unchanged.size,
            profilesRemoved = removed.size,
            errors = errors,
            warnings = warnings,
        )
    }

    /** Why [source] may not write over [current], or null when it may. */
    private fun conflict(current: Profile?, source: ProfileSource): String? = when {
        current == null || current.source == source -> null
        current.source == ProfileSource.USER -> "this id belongs to a profile created on this device, so it was not changed"
        source.rank() > current.source.rank() -> null
        else -> "this id is set by your organization's managed configuration, which takes precedence"
    }

    /** Same profile and same secret values: skip it, so an active tunnel is not restarted for nothing. */
    private suspend fun sameAs(old: Profile, draft: ProfileDraft): Boolean {
        val new = draft.profile
        if (old.copy(settings = new.settings, updatedAt = new.updatedAt) != new) return false
        val oldValues = old.settings.secretRefs().associateWith { secrets.get(it) ?: return false }
        return old.settings.withSecrets(oldValues) == new.settings.withSecrets(draft.secrets)
    }

    private fun reconnectIfAffected(changed: Set<String>, removed: Set<String>) {
        val active = when (val state = connection.state.value) {
            is TunnelState.Connected -> state.profileId
            is TunnelState.Connecting -> state.profileId
            else -> return
        }
        when (active) {
            in removed -> connection.disconnect()
            in changed -> connection.connect(ConnectTarget.Single(active))
        }
    }
}

private fun ProfileSource.rank() = when (this) {
    ProfileSource.USER -> 0
    ProfileSource.FILE_IMPORT -> 1
    ProfileSource.MANAGED_CONFIG -> 2
}

/** The settings as JSON with every secret ref replaced by its value. Refs are UUIDs, so no false hits. */
private fun ProtocolSettings.withSecrets(values: Map<SecretRef, String>): String =
    values.entries.fold(Json.encodeToString(ProtocolSettings.serializer(), this)) { text, (ref, value) ->
        text.replace("\"${ref.id}\"", Json.encodeToString(String.serializer(), value))
    }

private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

@Module
@InstallIn(SingletonComponent::class)
internal object ImporterModule {
    @Provides
    fun defaultProfileStore(settings: SettingsRepository) = DefaultProfileStore { settings.setDefaultProfile(it) }
}
