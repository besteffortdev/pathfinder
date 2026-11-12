package com.example.pathfinder_vpn.config.managed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.RestrictionsManager
import android.os.Bundle
import androidx.core.content.ContextCompat
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface ManagedPolicyRepository {
    /** Updated live when the MDM changes the managed configuration. */
    val policy: StateFlow<ManagedPolicy>

    /** Values the MDM set that could not be used, for the Settings screen. */
    val problems: StateFlow<List<String>>
}

@Singleton
internal class RestrictionsPolicyRepository @Inject constructor(
    @ApplicationContext context: Context,
) : ManagedPolicyRepository {
    private val manager = context.getSystemService(RestrictionsManager::class.java)
    private val initial = read()
    private val _policy = MutableStateFlow(initial.policy)
    private val _problems = MutableStateFlow(initial.problems)
    override val policy: StateFlow<ManagedPolicy> = _policy.asStateFlow()
    override val problems: StateFlow<List<String>> = _problems.asStateFlow()

    init {
        // This broadcast only reaches receivers registered at runtime.
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val parsed = read()
                _policy.value = parsed.policy
                _problems.value = parsed.problems
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_APPLICATION_RESTRICTIONS_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private fun read(): ParsedPolicy = PolicyParser.parse(manager.applicationRestrictions.toMap())
}

@Suppress("DEPRECATION") // Bundle.get: the values are of mixed types by design
private fun Bundle.toMap(): Map<String, Any?> = keySet().associateWith { get(it) }
