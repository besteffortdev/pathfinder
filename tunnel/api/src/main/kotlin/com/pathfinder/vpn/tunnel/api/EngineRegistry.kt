package com.pathfinder.vpn.tunnel.api

import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.VpnEdition
import dagger.BindsOptionalOf
import dagger.MapKey
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/** Adding a protocol = new engine module + one `@Binds @IntoMap @ProtocolKey(...)` binding. */
@MapKey
annotation class ProtocolKey(val value: Protocol)

/** Wraps every engine, so a profile with a `NetworkOptions.transport` reaches its server through the relay. */
fun interface EngineDecorator {
    fun decorate(engine: TunnelEngine): TunnelEngine
}

@Singleton
class EngineRegistry @Inject constructor(
    engines: Map<Protocol, @JvmSuppressWildcards TunnelEngine>,
    decorator: Optional<EngineDecorator>,
    val edition: VpnEdition = VpnEdition.STANDARD,
) {
    constructor(engines: Map<Protocol, TunnelEngine>) : this(engines, Optional.empty())

    private val engines: Map<Protocol, TunnelEngine> =
        decorator.map { d -> engines.mapValues { (_, engine) -> d.decorate(engine) } }.orElse(engines)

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

    @BindsOptionalOf
    abstract fun engineDecorator(): EngineDecorator
}
