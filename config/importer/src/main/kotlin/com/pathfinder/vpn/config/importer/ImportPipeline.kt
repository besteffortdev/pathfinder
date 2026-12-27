/*
 * Provisioning file -> profiles, secrets and failover groups (design section 8, steps 1-4 and 6).
 * Moving or deleting the file afterwards is the caller's job, since that depends on how it was read.
 *
 * Sources rank managed config > file import, and neither ever touches a profile created on the
 * device. A managed payload is the desired state of the managed profiles: always replace mode.
 */
package com.pathfinder.vpn.config.importer

import com.pathfinder.vpn.config.format.ImportMode
import com.pathfinder.vpn.config.format.ParsedProvisioning
import com.pathfinder.vpn.config.format.ProfileDraft
import com.pathfinder.vpn.config.format.ProvisioningParser
import com.pathfinder.vpn.core.database.FailoverGroupRepository
import com.pathfinder.vpn.core.database.FirewallRuleRepository
import com.pathfinder.vpn.core.database.ImportHistoryRepository
import com.pathfinder.vpn.core.database.ProfileRepository
import com.pathfinder.vpn.core.datastore.SettingsRepository
import com.pathfinder.vpn.core.model.ConnectTarget
import com.pathfinder.vpn.core.model.DnsFilterSettings
import com.pathfinder.vpn.core.model.FirewallRule
import com.pathfinder.vpn.core.model.ImportRecord
import com.pathfinder.vpn.core.model.ImportStatus
import com.pathfinder.vpn.core.model.NetworkOptions
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.ProfileSource
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.ProtocolSettings
import com.pathfinder.vpn.core.model.SecretRef
import com.pathfinder.vpn.core.model.TunnelState
import com.pathfinder.vpn.core.model.groupId
import com.pathfinder.vpn.core.model.secretRefs
import com.pathfinder.vpn.core.model.label
import com.pathfinder.vpn.core.model.nameOwner
import com.pathfinder.vpn.core.model.resolveTarget
import com.pathfinder.vpn.core.secrets.SecretStore
import com.pathfinder.vpn.tunnel.api.EngineRegistry
import com.pathfinder.vpn.tunnel.orchestrator.ConnectionManager
import com.pathfinder.vpn.tunnel.orchestrator.DefaultTargetSource
import com.pathfinder.vpn.tunnel.orchestrator.TunnelPolicySource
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Where the import stores the file's settings: they set the user's choices, which the managed policy may override. */
interface ImportSettingsStore {
    suspend fun setDefaultTarget(target: ConnectTarget)
    suspend fun setKillSwitch(enabled: Boolean)
    suspend fun setDnsFilter(settings: DnsFilterSettings)
    suspend fun setFirewallBlockByDefault(block: Boolean)
}

/** [names] from [fileName] were not imported: an earlier item in the file or a stored one has each name. */
data class IgnoredNames(val fileName: String, val source: ProfileSource, val names: List<String>)

/** The managed allowed_protocols policy, bound by config/managed. */
fun interface ProtocolPolicy {
    fun allows(protocol: Protocol): Boolean
}

/** Provisioning file -> profiles, secrets and failover groups (design 8, steps 1-4 and 6; rules in the file header). */
@Singleton
class ImportPipeline @Inject internal constructor(
    private val profiles: ProfileRepository,
    private val groups: FailoverGroupRepository,
    private val rules: FirewallRuleRepository,
    private val history: ImportHistoryRepository,
    private val secrets: SecretStore,
    private val settings: ImportSettingsStore,
    private val protocols: ProtocolPolicy,
    private val connection: ConnectionManager,
    private val engines: EngineRegistry,
    private val defaults: DefaultTargetSource,
    private val policies: TunnelPolicySource,
) {
    private val mutex = Mutex()

    private val _ignoredNames = MutableSharedFlow<IgnoredNames>(extraBufferCapacity = 8)

    /** Imports that left out profiles or groups because their name was taken, for a notification. */
    val ignoredNames: SharedFlow<IgnoredNames> = _ignoredNames.asSharedFlow()

    /**
     * [recordDuplicate] false: an unchanged re-delivery (managed config at every app start) leaves no history entry.
     * [conditions] is what else decides the result (allowed protocols): the same bytes are imported again when it changes.
     */
    suspend fun import(
        fileName: String,
        bytes: ByteArray,
        source: ProfileSource = ProfileSource.FILE_IMPORT,
        recordDuplicate: Boolean = true,
        conditions: String = "",
    ): ImportRecord =
        mutex.withLock {
            val base = ImportRecord(
                fileName = fileName,
                source = source,
                sha256 = sha256(bytes + conditions.toByteArray()),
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

    /** The content id [import] uses to spot a re-delivered file. */
    fun contentId(bytes: ByteArray): String = sha256(bytes)

    /** [bytes] are what [source] imported last, so importing them again changes nothing. */
    suspend fun isLastImport(bytes: ByteArray, source: ProfileSource = ProfileSource.FILE_IMPORT): Boolean =
        history.lastImportedSha(source) == sha256(bytes)

    /** Records a file that never reached the parser (too large, unreadable). */
    suspend fun reject(fileName: String, reason: String, source: ProfileSource = ProfileSource.FILE_IMPORT): ImportRecord =
        history.add(
            ImportRecord(
                fileName = fileName, source = source, sha256 = "", importedAt = Instant.now(),
                status = ImportStatus.FAILED, errors = listOf(reason),
            ),
        )

    /** Removes every profile and group [source] created, e.g. when the MDM clears the payload. Null when there were none. */
    suspend fun removeAll(source: ProfileSource, label: String): ImportRecord? = mutex.withLock {
        val gone = profiles.observeAll().first().filter { it.source == source }
        val goneGroups = groups.observeAll().first().filter { it.source == source }
        val goneRules = rules.replaceSource(source, emptyList())
        if (gone.isEmpty() && goneGroups.isEmpty() && goneRules == 0) return@withLock null
        profiles.applyImport(emptyList(), gone.map { it.id })
        groups.applyImport(emptyList(), goneGroups.map { it.id })
        gone.flatMap { it.secretRefs() }.forEach { secrets.delete(it) }
        reconnectIfAffected(emptySet(), gone.map { it.id }.toSet(), emptySet(), goneGroups.map { it.id }.toSet())
        history.add(
            ImportRecord(
                fileName = label, source = source, sha256 = "", importedAt = Instant.now(),
                status = ImportStatus.SUCCESS, profilesRemoved = gone.size, groupsRemoved = goneGroups.size,
            ),
        )
    }

    private suspend fun apply(parsed: ParsedProvisioning, source: ProfileSource, base: ImportRecord): ImportRecord {
        val errors = parsed.errors.toMutableList()
        val warnings = parsed.warnings.toMutableList()
        val existing = profiles.observeAll().first().associateBy { it.id }
        val existingGroups = groups.observeAll().first().associateBy { it.id }
        val managed = source == ProfileSource.MANAGED_CONFIG
        val replace = managed || parsed.mode == ImportMode.REPLACE
        val removed = if (replace) existing.values.filter { it.source == source && it.id !in parsed.mentionedIds } else emptyList()
        val removedGroups = if (replace) {
            existingGroups.values.filter { it.source == source && it.id !in parsed.mentionedGroupIds }
        } else {
            emptyList()
        }

        val candidates = parsed.profiles
            .map { if (managed) it.copy(profile = it.profile.copy(locked = true)) else it }
            .map { keepUserCredentials(existing[it.profile.id], it) }
            // Disabling is the user's choice, which a new import keeps.
            .map { draft -> existing[draft.profile.id]?.let { draft.copy(profile = draft.profile.copy(enabled = it.enabled)) } ?: draft }
            .filter { draft ->
                val id = draft.profile.id
                val problem = conflict(existing[id]?.source, source, "profile")
                    ?: engines.edition.rejection(draft.profile)
                    ?: "${draft.profile.protocol.label()} is not allowed by your organization".takeUnless { protocols.allows(draft.profile.protocol) }
                if (problem != null) errors += "Profile '$id': $problem"
                problem == null
            }
        val candidateGroups = parsed.groups
            .map { if (managed) it.copy(locked = true) else it }
            .filter { group ->
                val problem = conflict(existingGroups[group.id]?.source, source, "group")
                if (problem != null) errors += "Failover group '${group.id}': $problem"
                problem == null
            }

        // Names are unique across profiles and groups. The file's own repeats are already out (the
        // parser keeps the first); here a name kept by a stored profile or group wins over the file.
        val nameConflicts = parsed.duplicateNames.toMutableList()
        val gone = removed.map { it.id }.toSet() + candidates.map { it.profile.id }
        val goneGroups = removedGroups.map { it.id }.toSet() + candidateGroups.map { it.id }
        val staying = existing.values.filter { it.id !in gone }
        val stayingGroups = existingGroups.values.filter { it.id !in goneGroups }
        fun nameTaken(what: String, id: String, name: String): Boolean {
            val owner = nameOwner(name, staying, stayingGroups) ?: return false
            val kind = if (owner is ConnectTarget.Single) "profile" else "failover group"
            errors += "$what '$id': a $kind called '${name.trim()}' already exists, so this one was ignored"
            nameConflicts += name.trim()
            return true
        }
        val accepted = candidates.filterNot { nameTaken("Profile", it.profile.id, it.profile.name) }
        val acceptedGroups = candidateGroups.filterNot { nameTaken("Failover group", it.id, it.name) }

        val (unchanged, changed) = accepted.partition { draft -> existing[draft.profile.id]?.let { sameAs(it, draft) } == true }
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
        // The replaced and removed profiles' old secrets are no longer referenced (except kept credentials).
        val stillUsed = changed.flatMap { it.profile.secretRefs() }.toSet()
        (changed.mapNotNull { existing[it.profile.id] } + removed).flatMap { it.secretRefs() }
            .filter { it !in stillUsed }
            .forEach { secrets.delete(it) }

        // Groups: same precedence rules. A member may come from another source, now or later.
        val acceptedIds = accepted.map { it.profile.id }.toSet()
        val finalProfiles = existing.values.filter { it.id !in acceptedIds && it !in removed } + accepted.map { it.profile }
        val profileIds = finalProfiles.mapTo(HashSet()) { it.id }
        acceptedGroups.forEach { group ->
            group.profileIds.filter { it !in profileIds }.forEach { warnings += "Failover group '${group.id}': there is no profile '$it' yet" }
        }
        val changedGroups = acceptedGroups.filter { existingGroups[it.id] != it }
        groups.applyImport(changedGroups, removedGroups.map { it.id })

        // An id or a name, among everything stored after this import.
        parsed.defaultTargetRef?.let { ref ->
            val acceptedGroupIds = acceptedGroups.map { it.id }.toSet()
            val finalGroups = existingGroups.values.filter { it.id !in acceptedGroupIds && it !in removedGroups } + acceptedGroups
            val target = resolveTarget(ref, finalProfiles, finalGroups)
            if (target != null) settings.setDefaultTarget(target) else warnings += "settings.defaultConnectTarget: there is no profile or group '$ref'"
        }
        parsed.killSwitch?.let { settings.setKillSwitch(it) }
        parsed.dnsFilter?.let { settings.setDnsFilter(it) }
        parsed.firewallBlockByDefault?.let { settings.setFirewallBlockByDefault(it) }
        // A managed payload is the whole desired state: no firewallRules means none.
        val newRules = parsed.firewallRules ?: emptyList<FirewallRule>().takeIf { managed }
        val rulesChanged = newRules?.let { rules.replaceSource(source, it) } ?: 0
        reconnectIfAffected(
            changed.map { it.profile.id }.toSet(), removed.map { it.id }.toSet(),
            changedGroups.map { it.id }.toSet(), removedGroups.map { it.id }.toSet(),
        )

        val status = when {
            errors.isEmpty() -> ImportStatus.SUCCESS
            accepted.isEmpty() && removed.isEmpty() && acceptedGroups.isEmpty() && removedGroups.isEmpty() &&
                newRules.isNullOrEmpty() && rulesChanged == 0 && parsed.dnsFilter == null && parsed.firewallBlockByDefault == null -> ImportStatus.FAILED
            else -> ImportStatus.PARTIAL
        }
        if (nameConflicts.isNotEmpty()) _ignoredNames.tryEmit(IgnoredNames(base.fileName, source, nameConflicts.distinct()))
        return base.copy(
            status = status,
            profilesImported = changed.size,
            profilesUnchanged = unchanged.size,
            profilesRemoved = removed.size,
            groupsChanged = changedGroups.size,
            groupsRemoved = removedGroups.size,
            errors = errors,
            warnings = warnings,
        )
    }

    /** Why [source] may not write over a [what] from [current], or null when it may. */
    private fun conflict(current: ProfileSource?, source: ProfileSource, what: String): String? = when {
        current == null || current == source -> null
        current == ProfileSource.USER -> "this id belongs to a $what created on this device, so it was not changed"
        source.rank() > current.rank() -> null
        else -> "this id is set by your organization's managed configuration, which takes precedence"
    }

    /** Same profile and same secret values: skip it, so an active tunnel is not restarted for nothing. */
    private suspend fun sameAs(old: Profile, draft: ProfileDraft): Boolean {
        val new = draft.profile
        if (old.copy(settings = new.settings, network = new.network, updatedAt = new.updatedAt) != new) return false
        val oldValues = old.secretRefs().associateWith { secrets.get(it) ?: return false }
        // Kept credentials (keepUserCredentials) carry the old refs.
        val values = oldValues + draft.secrets
        return old.settings.withSecrets(oldValues) == new.settings.withSecrets(values) &&
            old.network.withSecrets(oldValues) == new.network.withSecrets(values)
    }

    /** Keeps the OpenVPN/SSL VPN credentials the user entered when an admin's profile without them is imported again. */
    private fun keepUserCredentials(old: Profile?, draft: ProfileDraft): ProfileDraft {
        val new = draft.profile.settings
        val previous = old?.settings
        val kept = when {
            new is ProtocolSettings.OpenVpn && previous is ProtocolSettings.OpenVpn ->
                if (new.usernameRef != null || previous.usernameRef == null) return draft
                else new.copy(usernameRef = previous.usernameRef, passwordRef = previous.passwordRef)
            new is ProtocolSettings.SslVpn && previous is ProtocolSettings.SslVpn ->
                if (new.usernameRef != null || previous.usernameRef == null) return draft
                else new.copy(usernameRef = previous.usernameRef, passwordRef = previous.passwordRef)
            else -> return draft
        }
        return draft.copy(profile = draft.profile.copy(settings = kept))
    }

    /** A session on a removed profile or group ends; one on a changed profile or group restarts. */
    private suspend fun reconnectIfAffected(changed: Set<String>, removed: Set<String>, changedGroups: Set<String>, removedGroups: Set<String>) {
        val state = connection.state.value
        val active = when (state) {
            is TunnelState.Connected -> state.profileId
            is TunnelState.Connecting -> state.profileId
            is TunnelState.FailingOver -> state.toProfileId
            else -> return
        }
        val group = state.groupId
        // Still looking for a member that works: any of them may be tried next, with its old settings.
        val tried = if (state is TunnelState.Connected || group == null) setOf(active) else groups.get(group)?.profileIds.orEmpty() + active
        when {
            group != null && group in removedGroups -> endOrReplace()
            group != null && (group in changedGroups || tried.any { it in changed || it in removed }) -> connection.connect(ConnectTarget.Group(group))
            group != null -> Unit
            active in removed -> endOrReplace()
            active in changed -> connection.connect(ConnectTarget.Single(active))
        }
    }

    /** The session's target is gone: Always reconnect goes on with the default that remains. */
    private suspend fun endOrReplace() {
        if (policies.current().alwaysReconnect && defaults.defaultTarget() != null) connection.connectDefault() else connection.disconnect()
    }
}

private fun ProfileSource.rank() = when (this) {
    ProfileSource.USER -> 0
    ProfileSource.FILE_IMPORT -> 1
    ProfileSource.MANAGED_CONFIG -> 2
}

/** The settings as JSON with every secret ref replaced by its value. Refs are UUIDs, so no false hits. */
private fun ProtocolSettings.withSecrets(values: Map<SecretRef, String>): String =
    withSecrets(Json.encodeToString(ProtocolSettings.serializer(), this), values)

/** The network options likewise (the relay's credentials). */
private fun NetworkOptions.withSecrets(values: Map<SecretRef, String>): String =
    withSecrets(Json.encodeToString(NetworkOptions.serializer(), this), values)

private fun withSecrets(json: String, values: Map<SecretRef, String>): String =
    values.entries.fold(json) { text, (ref, value) ->
        text.replace("\"${ref.id}\"", Json.encodeToString(String.serializer(), value))
    }

private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

@Module
@InstallIn(SingletonComponent::class)
internal object ImporterModule {
    @Provides
    fun importSettingsStore(repository: SettingsRepository) = object : ImportSettingsStore {
        override suspend fun setDefaultTarget(target: ConnectTarget) = repository.setDefaultTarget(target)
        override suspend fun setKillSwitch(enabled: Boolean) = repository.setKillSwitch(enabled)
        override suspend fun setDnsFilter(settings: DnsFilterSettings) = repository.setDnsFilter(settings)
        override suspend fun setFirewallBlockByDefault(block: Boolean) = repository.setFirewallBlockByDefault(block)
    }
}
