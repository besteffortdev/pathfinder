package com.example.pathfinder_vpn.config.managed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import com.example.pathfinder_vpn.config.importer.ImportPipeline
import com.example.pathfinder_vpn.config.importer.ProtocolPolicy
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.model.effectiveDefaultProfileId
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import com.example.pathfinder_vpn.tunnel.orchestrator.DefaultTargetSource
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Acts on the parts of the policy that change stored state: the inline payload and the default target. */
@Singleton
class ManagedPolicyApplier @Inject internal constructor(
    private val repository: ManagedPolicyRepository,
    private val pipeline: ImportPipeline,
    private val settings: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun start() {
        scope.launch {
            repository.policy
                .map { it.provisioningPayload to it.defaultProfileId }
                .distinctUntilChanged()
                .collect { (payload, defaultProfileId) ->
                    try {
                        applyPayload(payload)
                        applyDefault(defaultProfileId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not apply the managed configuration", e)
                    }
                }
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
     * [effectiveDefaultProfileId] enforces it anyway.
     */
    private suspend fun applyDefault(profileId: String?) {
        if (settings.settings.first().appliedManagedDefault == profileId) return
        if (profileId != null) settings.setDefaultProfile(profileId)
        settings.setAppliedManagedDefault(profileId)
    }

    private companion object {
        const val TAG = "ManagedPolicy"
        const val LABEL = "Managed configuration"
    }
}

/** The profile Home shows as selected, for always-on and the QS tile. */
internal class PolicyDefaultTarget @Inject constructor(
    private val settings: SettingsRepository,
    private val profiles: ProfileRepository,
    private val repository: ManagedPolicyRepository,
) : DefaultTargetSource {
    override suspend fun defaultTarget(): ConnectTarget? =
        effectiveDefaultProfileId(profiles.observeAll().first(), settings.settings.first().defaultProfileId, repository.policy.value)
            ?.let(ConnectTarget::Single)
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

    companion object {
        @Provides
        fun protocolPolicy(repository: ManagedPolicyRepository) = ProtocolPolicy { repository.policy.value.allows(it) }
    }
}
