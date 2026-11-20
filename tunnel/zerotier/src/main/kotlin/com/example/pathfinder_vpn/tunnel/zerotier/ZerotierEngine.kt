package com.example.pathfinder_vpn.tunnel.zerotier

import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.ZerotierIds
import com.example.pathfinder_vpn.tunnel.api.DeviceIdentity
import com.example.pathfinder_vpn.tunnel.api.EngineFiles
import com.example.pathfinder_vpn.tunnel.api.EngineState
import com.example.pathfinder_vpn.tunnel.api.EngineStats
import com.example.pathfinder_vpn.tunnel.api.ProtocolKey
import com.example.pathfinder_vpn.tunnel.api.TunConfig
import com.example.pathfinder_vpn.tunnel.api.TunFdProvider
import com.example.pathfinder_vpn.tunnel.api.TunnelEngine
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A ZeroTier network (design 6.6) through the ZeroTier core in libzerotier.so. The core only
 * speaks packets: this engine owns its UDP socket (protected), the tun, and the Ethernet
 * emulation ([EthernetBridge]) between the two, as ZeroTier's service does with a tap device.
 *
 * Each profile is a device with its own identity (EngineFiles), joined to one network. The
 * controller must authorize it; until then the attempt fails with the device address to authorize.
 * The fd from establish() may be the packet filter's socket: packets are read one at a time.
 */
@Singleton
internal class ZerotierEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) : TunnelEngine, DeviceIdentity {
    override val protocol = Protocol.ZEROTIER
    private val _state = MutableStateFlow<EngineState>(EngineState.Idle)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    /** One node per profile folder at a time (a session, or [deviceId] creating the identity). */
    private val identities = Mutex()
    private var run: Run? = null // guarded by this

    override suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit> {
        stop()
        _state.value = EngineState.Connecting
        return try {
            val settings = profile.settings as? ProtocolSettings.Zerotier ?: error("Not a ZeroTier profile")
            ZerotierIds.problem(settings)?.let { error(it) }
            withContext(Dispatchers.IO) { ZerotierNative.load() }
            val next = Run(profile, settings, tun)
            synchronized(this) { run = next }
            val config = next.connect()
            _state.value = EngineState.Connected(config)
            Result.success(Unit)
        } catch (e: CancellationException) {
            stop()
            throw e
        } catch (e: Exception) {
            stop()
            _state.value = EngineState.Failed(e.message ?: "ZeroTier could not start")
            Result.failure(e)
        } catch (e: LinkageError) { // libzerotier.so missing for this ABI
            stop()
            _state.value = EngineState.Failed("ZeroTier is not available on this device (${e.message})")
            Result.failure(IOException(e))
        }
    }

    override suspend fun stop() {
        val old = synchronized(this) { run.also { run = null } } ?: return
        withContext(NonCancellable + Dispatchers.IO) { old.close() }
        _state.value = EngineState.Idle
    }

    /** No handshake to report: a network has many peers. Health is the session itself, or a probe. */
    override suspend fun statistics(): EngineStats? = null

    override suspend fun deviceId(profileId: String): String = identities.withLock {
        withContext(Dispatchers.IO) {
            val dir = EngineFiles.dir(context, ENGINE, profileId).apply { mkdirs() }
            ZerotierState.publicIdentity(dir) ?: run {
                ZerotierNative.load()
                val state = ZerotierState(dir, null)
                // Only the identity: no network, no packets.
                val node = ZerotierNative.create(object : ZerotierNative.Callbacks {
                    override fun stateGet(type: Int, id0: Long, id1: Long) = state.get(type, id0)
                    override fun statePut(type: Int, id0: Long, id1: Long, data: ByteArray?) = state.put(type, id0, data)
                    override fun wireSend(address: ByteArray, port: Int, data: ByteArray, ttl: Int) = false
                    override fun frame(networkId: Long, sourceMac: Long, destMac: Long, etherType: Int, data: ByteArray) = Unit
                    override fun networkConfig(networkId: Long, operation: Int, config: String?) = 0
                    override fun event(event: Int, message: String?) = Unit
                }, System.currentTimeMillis())
                try {
                    ZerotierIds.address(ZerotierNative.address(node))
                } finally {
                    ZerotierNative.delete(node)
                }
            }
        }
    }

    private fun report(from: Run, state: EngineState) {
        if (synchronized(this) { run === from }) _state.value = state
    }

    /** One session: the node, its socket and the tun, from join to [close]. */
    private inner class Run(
        private val profile: Profile,
        private val settings: ProtocolSettings.Zerotier,
        private val tun: TunFdProvider,
    ) : ZerotierNative.Callbacks {
        private val networkId = ZerotierIds.networkIdValue(ZerotierIds.networkId(settings.networkId)!!)
        private val dir = EngineFiles.dir(context, ENGINE, profile.id).apply { mkdirs() }
        private val store = ZerotierState(dir, settings.planet?.let(ZerotierIds::planet))
        private val socket = DatagramSocket(null as SocketAddress?)
        private val connected = CompletableDeferred<TunConfig>()
        private val bridge = EthernetBridge(networkId, network = ::sendFrame, tun = ::writeTun)
        /** Configuration changes, in order and outside the core's callbacks (which must not call back in). */
        private val configs = Executors.newSingleThreadExecutor { Thread(it, "zerotier-config") }
        private val wake = Object()

        @Volatile private var node = 0L
        @Volatile private var closing = false
        @Volatile private var device = "?"
        @Volatile private var mac = 0L
        @Volatile private var deadline = 0L
        @Volatile private var current: TunConfig? = null
        /** Our own duplicate of the current tun descriptor; earlier ones are closed in [close]. */
        @Volatile private var tunFd: ParcelFileDescriptor? = null
        /** The descriptor [tunLoop] reads; it closes the previous one when [tunFd] changes (an open tun keeps the old interface up). */
        @Volatile private var reading: ParcelFileDescriptor? = null
        private var subscribed = emptyList<Pair<Long, Long>>() // config thread only

        private val threads = listOf(
            Thread(::receiveLoop, "zerotier-udp"),
            Thread(::tunLoop, "zerotier-tun"),
            Thread(::taskLoop, "zerotier-tasks"),
        )

        suspend fun connect(): TunConfig {
            withContext(Dispatchers.IO) {
                socket.bind(InetSocketAddress(0))
                ParcelFileDescriptor.fromDatagramSocket(socket).use { if (!tun.protect(it.fd)) throw IOException("Could not protect the ZeroTier socket") }
                // Creating an identity takes a moment of CPU on first use.
                identities.withLock { node = ZerotierNative.create(this@Run, System.currentTimeMillis()) }
                device = ZerotierIds.address(ZerotierNative.address(node))
                Log.i(TAG, "${profile.name}: device $device, port ${socket.localPort}, joining ${settings.networkId}")
                settings.moons.mapNotNull(ZerotierIds::moon).forEach { ZerotierNative.orbit(node, it.worldId, it.seed) }
                localAddresses()
                val joined = ZerotierNative.join(node, networkId)
                if (joined != 0) throw IOException("ZeroTier could not join network ${settings.networkId} (result $joined)")
            }
            threads.forEach(Thread::start)
            return connected.await()
        }

        // --- Callbacks from the core (any of our threads) ----------------------------------------

        override fun stateGet(type: Int, id0: Long, id1: Long): ByteArray? = store.get(type, id0)

        override fun statePut(type: Int, id0: Long, id1: Long, data: ByteArray?) = store.put(type, id0, data)

        override fun wireSend(address: ByteArray, port: Int, data: ByteArray, ttl: Int): Boolean = try {
            socket.send(DatagramPacket(data, data.size, InetAddress.getByAddress(address), port))
            true
        } catch (e: IOException) {
            false // e.g. IPv6 on a network without it
        }

        override fun frame(networkId: Long, sourceMac: Long, destMac: Long, etherType: Int, data: ByteArray) {
            if (networkId == this.networkId && !closing) bridge.fromNetwork(sourceMac, destMac, etherType, data)
        }

        override fun networkConfig(networkId: Long, operation: Int, config: String?): Int {
            if (networkId != this.networkId || config == null || closing) return 0
            if (operation == ZerotierNative.ConfigOperation.UP || operation == ZerotierNative.ConfigOperation.UPDATE) {
                val parsed = ZerotierConfig.parse(config)
                try {
                    configs.execute { apply(parsed) }
                } catch (e: java.util.concurrent.RejectedExecutionException) {
                    // closing
                }
            }
            return 0
        }

        override fun event(event: Int, message: String?) {
            when (event) {
                ZerotierNative.Event.ONLINE -> Log.i(TAG, "${profile.name}: online")
                ZerotierNative.Event.OFFLINE -> Log.i(TAG, "${profile.name}: offline (no root server reachable)")
                ZerotierNative.Event.IDENTITY_COLLISION -> fail("Another ZeroTier device has this device's address: remove the profile's identity")
            }
        }

        // --- Configuration -----------------------------------------------------------------------

        private fun apply(config: NetworkConfig) {
            if (closing) return
            if (config.status == NetworkConfig.STATUS_REQUESTING) return
            ZerotierConfig.problem(config, settings, device)?.let { return fail(it) }
            val wanted = ZerotierConfig.tun(profile.name, config, settings)
            val iface = EthernetBridge.Interface(config.mac, ZerotierConfig.addresses(config, settings), ZerotierConfig.routes(config, settings))
            mac = config.mac
            bridge.configure(iface)
            val groups = bridge.multicastGroups(iface)
            (subscribed - groups.toSet()).forEach { (m, adi) -> ZerotierNative.unsubscribe(node, networkId, m, adi) }
            (groups - subscribed.toSet()).forEach { (m, adi) -> ZerotierNative.subscribe(node, networkId, m, adi) }
            subscribed = groups
            if (wanted != current) {
                try {
                    val provided = tun.establish(wanted)
                    val mine = provided.dup()
                    tunFd = mine
                    current = wanted
                    Log.i(TAG, "${profile.name}: ${wanted.addresses.joinToString()} routes ${wanted.routes.joinToString()}")
                } catch (e: Exception) {
                    return fail("ZeroTier could not set up the tunnel: ${e.message}")
                }
                if (connected.isCompleted) report(this, EngineState.Connected(wanted))
            }
            connected.complete(wanted)
        }

        private fun fail(reason: String) {
            if (closing) return
            Log.w(TAG, "${profile.name}: $reason")
            if (!connected.completeExceptionally(IOException(reason))) report(this, EngineState.Failed(reason))
        }

        // --- Data path ---------------------------------------------------------------------------

        private fun sendFrame(destMac: Long, etherType: Int, frame: ByteArray, length: Int) {
            val n = node
            if (n == 0L || closing) return
            onDeadline(ZerotierNative.processFrame(n, System.currentTimeMillis(), networkId, mac, destMac, etherType, frame, 0, length))
        }

        private fun writeTun(packet: ByteArray, offset: Int, length: Int) {
            val fd = tunFd ?: return
            try {
                Os.write(fd.fileDescriptor, packet, offset, length)
            } catch (e: ErrnoException) {
                // The tun is being replaced or closed, or it is full: drop, as a network would.
            } catch (e: IOException) {
            }
        }

        private fun receiveLoop() {
            val buffer = ByteArray(16_384)
            val packet = DatagramPacket(buffer, buffer.size)
            while (!closing) {
                try {
                    packet.length = buffer.size
                    socket.receive(packet)
                } catch (e: IOException) {
                    if (closing) return
                    Thread.sleep(100)
                    continue
                }
                val from = packet.address?.address ?: continue
                onDeadline(ZerotierNative.processWirePacket(node, System.currentTimeMillis(), from, packet.port, buffer, packet.length))
            }
        }

        private fun tunLoop() {
            val buffer = ByteArray(65_536)
            while (!closing) {
                val fd = tunFd
                if (fd !== reading) {
                    reading?.let { runCatching { it.close() } }
                    reading = fd
                }
                if (fd == null) {
                    synchronized(wake) { wake.wait(200) }
                    continue
                }
                try {
                    val poll = StructPollfd().apply {
                        this.fd = fd.fileDescriptor
                        events = OsConstants.POLLIN.toShort()
                    }
                    if (Os.poll(arrayOf(poll), POLL_MS) <= 0 || fd !== tunFd) continue
                    if (poll.revents.toInt() and OsConstants.POLLIN == 0) {
                        Thread.sleep(50) // error or hang-up: the tun is being replaced
                        continue
                    }
                    val length = Os.read(fd.fileDescriptor, buffer, 0, buffer.size)
                    if (length > 0) bridge.fromTun(buffer, length)
                } catch (e: ErrnoException) {
                    if (closing) return
                    Thread.sleep(50)
                } catch (e: IOException) {
                    if (closing) return
                    Thread.sleep(50)
                }
            }
        }

        private fun taskLoop() {
            var addressesAt = System.currentTimeMillis()
            while (!closing) {
                val now = System.currentTimeMillis()
                if (now >= deadline) onDeadline(ZerotierNative.backgroundTasks(node, now))
                // Paths on the same LAN: the core tells peers about our local addresses.
                if (now - addressesAt > LOCAL_ADDRESSES_MS) {
                    addressesAt = now
                    localAddresses()
                }
                val wait = (deadline - System.currentTimeMillis()).coerceIn(10, 1_000)
                synchronized(wake) { if (!closing) wake.wait(wait) }
            }
        }

        private fun onDeadline(value: Long) {
            if (value < 0) return fail("ZeroTier stopped (internal error ${-value})")
            val earlier = value < deadline
            deadline = value
            if (earlier) synchronized(wake) { wake.notifyAll() }
        }

        /** This phone's addresses outside the VPN, with our port. */
        private fun localAddresses() {
            val n = node
            if (n == 0L) return
            val port = socket.localPort
            val ours = current?.addresses.orEmpty().mapNotNull(IpPrefix::parse)
            val found = try {
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                    .filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") }
                    .flatMap { it.inetAddresses.toList() }
                    .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress && !(it is Inet6Address && it.isSiteLocalAddress) }
                    .filter { a -> ours.none { it.bytes.contentEquals(a.address) } }
            } catch (e: Exception) {
                emptyList()
            }
            ZerotierNative.clearLocalAddresses(n)
            found.forEach { ZerotierNative.addLocalAddress(n, it.address, port) }
        }

        fun close() {
            closing = true
            connected.completeExceptionally(IOException("Stopped"))
            socket.close()
            synchronized(wake) { wake.notifyAll() }
            threads.forEach { it.join(STOP_WAIT_MS) } // returns at once for a thread never started
            configs.shutdownNow()
            val idle = configs.awaitTermination(STOP_WAIT_MS, TimeUnit.MILLISECONDS) && threads.none(Thread::isAlive)
            val n = node
            node = 0
            // Never free the node while one of our threads may still be inside it.
            if (n != 0L) {
                if (idle) ZerotierNative.delete(n) else Log.w(TAG, "${profile.name}: a ZeroTier thread did not stop; the node is left behind")
            }
            listOfNotNull(reading, tunFd).distinct().forEach { runCatching { it.close() } }
            reading = null
            tunFd = null
        }
    }

    private companion object {
        const val TAG = "ZeroTier"
        const val ENGINE = "zerotier"
        const val POLL_MS = 500
        const val STOP_WAIT_MS = 5_000L
        const val LOCAL_ADDRESSES_MS = 60_000L
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class ZerotierModule {
    @Binds
    @IntoMap
    @ProtocolKey(Protocol.ZEROTIER)
    abstract fun engine(impl: ZerotierEngine): TunnelEngine

    @Binds
    @IntoMap
    @ProtocolKey(Protocol.ZEROTIER)
    abstract fun identity(impl: ZerotierEngine): DeviceIdentity
}
