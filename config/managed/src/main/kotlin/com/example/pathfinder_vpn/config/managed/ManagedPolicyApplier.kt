package com.example.pathfinder_vpn.config.managed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import com.example.pathfinder_vpn.config.importer.ImportPipeline
import com.example.pathfinder_vpn.config.importer.EncryptionPolicy
import com.example.pathfinder_vpn.config.importer.ProtocolPolicy
import com.example.pathfinder_vpn.core.database.FailoverGroupRepository
import com.example.pathfinder_vpn.core.database.FirewallRuleRepository
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.FilterPolicy
import com.example.pathfinder_vpn.core.model.KillSwitchMode
import com.example.pathfinder_vpn.core.model.effectiveDnsFilter
import com.example.pathfinder_vpn.core.model.effectiveRules
import com.example.pathfinder_vpn.core.model.filterPolicy
import com.example.pathfinder_vpn.tunnel.packet.FilterPolicySource
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.model.effectiveDefaultTarget
import com.example.pathfinder_vpn.core.model.resolveTarget
import com.example.pathfinder_vpn.core.model.effectiveKillSwitch
import com.example.pathfinder_vpn.core.model.effectiveBlockOnStop
import com.example.pathfinder_vpn.core.model.effectiveFirewallBlockByDefault
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import com.example.pathfinder_vpn.tunnel.orchestrator.DefaultTargetSource
import com.example.pathfinder_vpn.tunnel.orchestrator.TunnelPolicy
import com.example.pathfinder_vpn.tunnel.orchestrator.TunnelPolicySource
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Acts on the parts of the policy that change stored state: the inline payload, the default target and the kill switch. */
@Singleton
class ManagedPolicyApplier @Inject internal constructor(
    private val repository: ManagedPolicyRepository,
    private val pipeline: ImportPipeline,
    private val settings: SettingsRepository,
    private val profiles: ProfileRepository,
    private val groups: FailoverGroupRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun start() {
        scope.launch {
            repository.policy
                .map { it.provisioningPayload to it.killSwitch }
                .distinctUntilChanged()
                .collect { (payload, killSwitch) ->
                    guarded {
                        applyPayload(payload)
                        applyKillSwitch(killSwitch)
                    }
                }
        }
        // A default given by name may match only once the payload or a file has created it.
        scope.launch {
            combine(
                repository.policy.map { it.defaultTargetRef }.distinctUntilChanged(),
                profiles.observeAll(),
                groups.observeAll(),
            ) { ref, list, groupList -> ref to ref?.let { resolveTarget(it, list, groupList) } }
                .distinctUntilChanged()
                .collect { (ref, target) -> guarded { applyDefault(ref, target) } }
        }
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not apply the managed configuration", e)
        }
    }

    /** Runs at every app start too: unchanged payloads leave no history entry. */
    private suspend fun applyPayload(payload: String?) {
        if (payload == null) {
            pipeline.removeAll(ProfileSource.MANAGED_CONFIG, LABEL)
        } else {
            pipeline.import(LABEL, payload.toByteArray(), ProfileSource.MANAGED_CONFIG, recordDuplicate = false)
        }
    }

    /**
     * A new managed default is pushed once into the stored choice, so it takes effect even when
     * switching is allowed; the user may still switch afterwards. When switching is not allowed,
     * [effectiveDefaultTarget] enforces it anyway. [ref] is what the MDM wrote (an id or a name);
     * it is pushed once it matches a profile or group.
     */
    private suspend fun applyDefault(ref: String?, target: ConnectTarget?) {
        if (settings.settings.first().appliedManagedDefault == ref) return
        if (ref != null && target == null) return
        if (target != null) settings.setDefaultTarget(target)
        settings.setAppliedManagedDefault(ref)
    }

    /** off and on set the user's switch once; on_locked is enforced by [effectiveKillSwitch]. */
    private suspend fun applyKillSwitch(mode: KillSwitchMode?) {
        if (settings.settings.first().appliedManagedKillSwitch == mode?.name) return
        if (mode == KillSwitchMode.OFF || mode == KillSwitchMode.ON) settings.setKillSwitch(mode == KillSwitchMode.ON)
        settings.setAppliedManagedKillSwitch(mode?.name)
    }

    private companion object {
        const val TAG = "ManagedPolicy"
        const val LABEL = "Managed configuration"
    }
}

/** The target Home shows as selected, for always-on and the QS tile. */
internal class PolicyDefaultTarget @Inject constructor(
    private val settings: SettingsRepository,
    private val profiles: ProfileRepository,
    private val groups: FailoverGroupRepository,
    private val repository: ManagedPolicyRepository,
) : DefaultTargetSource {
    override suspend fun defaultTarget(): ConnectTarget? = effectiveDefaultTarget(
        profiles.observeAll().first(),
        groups.observeAll().first(),
        settings.settings.first().defaultTarget,
        repository.policy.value,
    )

    override val changes: Flow<Unit> =
        combine(profiles.observeAll(), groups.observeAll(), settings.settings, repository.policy) { _, _, _, _ -> }
}

/** Settings and managed policy, as each connection attempt needs them. */
internal class ManagedTunnelPolicy @Inject constructor(
    private val settings: SettingsRepository,
    private val repository: ManagedPolicyRepository,
) : TunnelPolicySource {
    override suspend fun current(): TunnelPolicy {
        val user = settings.settings.first()
        val policy = repository.policy.value
        return TunnelPolicy(
            killSwitch = effectiveKillSwitch(user, policy),
            blockOnStop = effectiveBlockOnStop(user, policy),
            splitAppMode = policy.splitTunnelAppMode,
            splitPackages = policy.splitTunnelPackages,
            excludedRoutes = policy.excludedRoutes,
            allowLan = policy.allowLan,
            healthCheckUrl = policy.healthCheckUrl,
            connectTimeoutSec = policy.failoverConnectTimeoutSec,
            allowedProtocols = policy.allowedProtocols,
        )
    }
}

/** User settings, file and managed rules, managed DNS filter keys: what the packet filter enforces. */
internal class ManagedFilterPolicy @Inject constructor(
    settings: SettingsRepository,
    rules: FirewallRuleRepository,
    repository: ManagedPolicyRepository,
) : FilterPolicySource {
    override val policy: Flow<FilterPolicy> = combine(settings.settings, rules.observeAll(), repository.policy) { user, stored, managed ->
        filterPolicy(
            effectiveDnsFilter(user.dnsFilter, managed),
            effectiveRules(stored, managed.firewallRules),
            blockByDefault = effectiveFirewallBlockByDefault(user, managed),
        )
    }.distinctUntilChanged()
}

/** auto_connect_on_boot. Always-on VPN set by the MDM is the stronger option; this covers the rest. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val deps = EntryPointAccessors.fromApplication(context.applicationContext, BootEntryPoint::class.java)
        if (!deps.policy().policy.value.autoConnectOnBoot) return
        // Without consent there is nothing to do from the background; always-on does not need it.
        if (VpnService.prepare(context) != null) return
        val connection = deps.connection()
        when (connection.state.value) {
            TunnelState.Disconnected, is TunnelState.Error -> connection.connectDefault()
            else -> Unit // always-on already started it
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface BootEntryPoint {
    fun policy(): ManagedPolicyRepository
    fun connection(): ConnectionManager
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class ManagedModule {
    @Binds
    abstract fun repository(impl: RestrictionsPolicyRepository): ManagedPolicyRepository

    @Binds
    abstract fun defaultTarget(impl: PolicyDefaultTarget): DefaultTargetSource

    @Binds
    abstract fun tunnelPolicy(impl: ManagedTunnelPolicy): TunnelPolicySource

    @Binds
    abstract fun filterPolicy(impl: ManagedFilterPolicy): FilterPolicySource

    companion object {
        @Provides
        fun protocolPolicy(repository: ManagedPolicyRepository) = ProtocolPolicy { repository.policy.value.allows(it) }

        @Provides
        fun encryptionPolicy(repository: ManagedPolicyRepository): EncryptionPolicy = object : EncryptionPolicy {
            override val decryptionKeys get() = repository.policy.value.provisioningDecryptionKey
            override val requireEncryption get() = repository.policy.value.requireEncryptedFiles
        }
    }
}
