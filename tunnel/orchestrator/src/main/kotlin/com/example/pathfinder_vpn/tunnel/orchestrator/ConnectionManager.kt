package com.example.pathfinder_vpn.tunnel.orchestrator

import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.tunnel.api.TunFdProvider
import kotlinx.coroutines.flow.StateFlow

/** What UI, widgets and the QS tile talk to. */
interface ConnectionManager {
    val state: StateFlow<TunnelState>

    /** Caller must already hold VPN consent (VpnService.prepare() == null). */
    fun connect(target: ConnectTarget)

    /** Connects to the profile selected on Home. Same consent requirement as [connect]. */
    fun connectDefault()
    fun disconnect()
}

/** Starts and stops the VpnService that hosts the tun. Implemented in tunnel/service. */
interface TunnelHost {
    fun start()
    fun stop()
}

/** The VpnService side of the conversation with the orchestrator. */
interface TunnelSession {
    /** The service is up and in the foreground: bring up the pending target on its tun. */
    suspend fun start(tun: TunFdProvider)

    /** The service is gone (stopped, revoked or killed): release the engine. */
    fun hostDestroyed()
}
