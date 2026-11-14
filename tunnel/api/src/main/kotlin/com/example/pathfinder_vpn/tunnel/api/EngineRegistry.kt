package com.example.pathfinder_vpn.tunnel.api

import com.example.pathfinder_vpn.core.model.Protocol
import dagger.MapKey
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import javax.inject.Inject
import javax.inject.Singleton

/** Adding a protocol = new engine module + one `@Binds @IntoMap @ProtocolKey(...)` binding. */
@MapKey
annotation class ProtocolKey(val value: Protocol)

@Singleton
class EngineRegistry @Inject constructor(
    private val engines: Map<Protocol, @JvmSuppressWildcards TunnelEngine>,
) {
    operator fun get(protocol: Protocol): TunnelEngine? = engines[protocol]
    val protocols: Set<Protocol> get() = engines.keys
}

@Module
@InstallIn(SingletonComponent::class)
abstract class EngineRegistryModule {
    @Multibinds
    abstract fun engines(): Map<Protocol, TunnelEngine>

    @Multibinds
    abstract fun deviceSignIns(): Map<Protocol, DeviceSignIn>
}
