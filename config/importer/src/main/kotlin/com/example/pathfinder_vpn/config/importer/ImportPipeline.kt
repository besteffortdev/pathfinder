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

/**
 * Provisioning file -> profiles and secrets (design section 8, steps 1-4 and 6). Moving or
 * deleting the file afterwards is the caller's job, since that depends on how it was read.
 */
@Singleton
class ImportPipeline @Inject internal constructor(
    private val profiles: ProfileRepository,
    private val history: ImportHistoryRepository,
    private val secrets: SecretStore,
    private val defaults: DefaultProfileStore,
    private val connection: ConnectionManager,
    private val engines: EngineRegistry,
) {
    private val mutex = Mutex()

    suspend fun import(fileName: String, bytes: ByteArray, source: ProfileSource = ProfileSource.FILE_IMPORT): ImportRecord =
        mutex.withLock {
            val base = ImportRecord(fileName = fileName, sha256 = sha256(bytes), importedAt = Instant.now(), status = ImportStatus.FAILED)
            val record = when {
                history.hasImported(base.sha256) ->
                    base.copy(status = ImportStatus.DUPLICATE, warnings = listOf("This file was imported before, so nothing changed"))
                else -> ProvisioningParser.parse(bytes.decodeToString(), source, base.importedAt).fold(
                    onSuccess = { apply(it, source, base) },
                    onFailure = { base.copy(errors = listOf(it.message ?: "The file could not be read")) },
                )
            }
            history.add(record)
        }

    /** Records a file that never reached the parser (too large, unreadable). */
    suspend fun reject(fileName: String, reason: String): ImportRecord =
        history.add(ImportRecord(fileName = fileName, sha256 = "", importedAt = Instant.now(), status = ImportStatus.FAILED, errors = listOf(reason)))

    private suspend fun apply(parsed: ParsedProvisioning, source: ProfileSource, base: ImportRecord): ImportRecord {
        val errors = parsed.errors.toMutableList()
        val warnings = parsed.warnings.toMutableList()
        val existing = profiles.observeAll().first().associateBy { it.id }

        // Imports never touch profiles created on the device (or, later, by another source).
        val accepted = parsed.profiles.filter { draft ->
            val current = existing[draft.profile.id]
            val ours = current == null || current.source == source
            if (!ours) errors += "Profile '${draft.profile.id}': this id belongs to a profile created on this device, so it was not changed"
            ours
        }
        val (unchanged, changed) = accepted.partition { draft -> existing[draft.profile.id]?.let { sameAs(it, draft) } == true }
        val removed = if (parsed.mode == ImportMode.REPLACE) {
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

/** The settings as JSON with every secret ref replaced by its value. Refs are UUIDs, so no false hits. */
private fun ProtocolSettings.withSecrets(values: Map<SecretRef, String>): String =
    values.entries.fold(Json.encodeToString(ProtocolSettings.serializer(), this)) { text, (ref, value) ->
        text.replace("\"${ref.id}\"", Json.encodeToString(String.serializer(), value))
    }

private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

private fun Protocol.label() = when (this) {
    Protocol.WIREGUARD -> "WireGuard"
    Protocol.OPENVPN -> "OpenVPN"
    Protocol.IKEV2 -> "IKEv2"
    Protocol.SSL_VPN -> "SSL VPN"
}

@Module
@InstallIn(SingletonComponent::class)
internal object ImporterModule {
    @Provides
    fun defaultProfileStore(settings: SettingsRepository) = DefaultProfileStore { settings.setDefaultProfile(it) }
}
