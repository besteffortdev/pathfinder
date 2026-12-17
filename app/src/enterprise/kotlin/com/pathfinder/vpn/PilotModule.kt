package com.pathfinder.vpn

import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.Transport
import com.pathfinder.vpn.core.model.TransportEndpoints
import com.pathfinder.vpn.tunnel.api.DeviceIdentity
import com.pathfinder.vpn.tunnel.api.Relay
import com.pathfinder.vpn.tunnel.api.RelayFactory
import com.pathfinder.vpn.tunnel.api.WireGuardKeys
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import java.net.InetAddress

/** Shared UI dependencies for features that have no implementation in this APK. */
@Module
@InstallIn(SingletonComponent::class)
abstract class PilotModule {
    @Multibinds
    abstract fun identities(): Map<Protocol, DeviceIdentity>

    companion object {
        @Provides
        fun keys(): WireGuardKeys = object : WireGuardKeys {
            override fun publicKey(privateKey: String): String? = null
            override fun generatePrivateKey(): String = error("WireGuard is unavailable in Enterprise Pilot")
        }

        @Provides
        fun relays(): RelayFactory = object : RelayFactory {
            override suspend fun webSocket(
                transport: Transport.WebSocket,
                target: String,
                mode: TransportEndpoints.Mode,
                credentials: String?,
                protect: (Int) -> Boolean,
                resolve: (String) -> List<InetAddress>,
            ): Relay = error("Relays are unavailable in Enterprise Pilot")
        }
    }
}
