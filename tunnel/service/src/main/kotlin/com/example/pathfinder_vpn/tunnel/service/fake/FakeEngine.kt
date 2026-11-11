package com.example.pathfinder_vpn.tunnel.service.fake

import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.tunnel.api.EngineState
import com.example.pathfinder_vpn.tunnel.api.EngineStats
import com.example.pathfinder_vpn.tunnel.api.ProtocolKey
import com.example.pathfinder_vpn.tunnel.api.TunConfig
import com.example.pathfinder_vpn.tunnel.api.TunFdProvider
import com.example.pathfinder_vpn.tunnel.api.TunnelEngine
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Phase 0 placeholder, registered as the WireGuard engine. Establishes a real tun with an address
 * but no routes, so the full consent -> service -> tun path runs while device traffic keeps using
 * the underlying network. TODO(Phase 1): delete this package when WireGuardEngine lands.
 */
internal class FakeEngine @Inject constructor() : TunnelEngine {
    override val protocol = Protocol.WIREGUARD
    private val _state = MutableStateFlow<EngineState>(EngineState.Idle)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    override suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit> {
        _state.value = EngineState.Connecting
        delay(800) // pretend to negotiate
        val config = TunConfig(sessionName = profile.name, addresses = listOf("10.111.0.2/32"))
        return runCatching<Unit> { tun.establish(config) }
            .onSuccess { _state.value = EngineState.Connected(config) }
            .onFailure { _state.value = EngineState.Failed(it.message ?: "Could not establish tun") }
    }

    override suspend fun stop() {
        _state.value = EngineState.Idle
    }

    override suspend fun statistics(): EngineStats? = null
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class FakeEngineModule {
    @Binds
    @IntoMap
    @ProtocolKey(Protocol.WIREGUARD)
    abstract fun wireGuard(engine: FakeEngine): TunnelEngine
}
