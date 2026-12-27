package com.pathfinder.vpn.tunnel.packet

import com.pathfinder.vpn.core.model.Domains
import com.pathfinder.vpn.core.model.FilterPolicy
import com.pathfinder.vpn.core.model.FirewallRule
import com.pathfinder.vpn.core.model.FirewallTarget
import com.pathfinder.vpn.core.model.PortRanges
import java.util.concurrent.ConcurrentHashMap

/** The app that owns a connection, as ConnectivityManager.getConnectionOwnerUid reports it; -1 if unknown. */
fun interface UidResolver {
    fun uid(protocol: Int, local: ByteArray, localPort: Int, remote: ByteArray, remotePort: Int): Int
}

/** A [FilterPolicy] made ready for per-packet use. Immutable: a new policy means a new instance. */
class CompiledPolicy(
    val source: FilterPolicy,
    blocklist: DomainSet,
    /** With [FilterPolicy.blockByDefault]: this app's uid, whose own connections (health checks, DoH) still pass. */
    internal val ownUid: Int = -1,
    /** With [FilterPolicy.blockByDefault]: the tun's DNS servers, which lookups (port 53) may still reach. */
    dnsServers: List<String> = emptyList(),
    /** Package name -> uid, or null when the app is not installed (its rules then match nothing). */
    uidOf: (String) -> Int?,
) {
    internal class Rule(
        val block: Boolean,
        val inbound: Boolean,
        /** -1: any app. */
        val uid: Int,
        val protocols: IntArray?,
        val network: FirewallTarget.Network?,
        val host: String?,
        val ports: List<IntRange>?,
    )

    internal val rules: List<Rule> = source.rules.mapNotNull { rule ->
        val target = rule.destination?.let(FirewallTarget::parse)
        Rule(
            block = rule.action == FirewallRule.Action.BLOCK,
            inbound = rule.direction == FirewallRule.Direction.INBOUND,
            uid = rule.appPackage?.let { uidOf(it) ?: return@mapNotNull null } ?: -1,
            protocols = when (rule.protocol) {
                FirewallRule.L4.ANY -> null
                FirewallRule.L4.TCP -> intArrayOf(Proto.TCP)
                FirewallRule.L4.UDP -> intArrayOf(Proto.UDP)
                FirewallRule.L4.ICMP -> intArrayOf(Proto.ICMP, Proto.ICMPV6)
            },
            network = target as? FirewallTarget.Network,
            host = (target as? FirewallTarget.Host)?.name,
            ports = rule.ports?.let(PortRanges::parse),
        )
    }
    internal val outboundRules = rules.filter { !it.inbound }
    internal val inboundRules = rules.filter { it.inbound }
    internal val blockByDefault = source.blockByDefault
    internal val judgesOutbound = outboundRules.isNotEmpty() || blockByDefault
    internal val judgesInbound = inboundRules.isNotEmpty() || blockByDefault
    internal val dnsAddresses: AddressSet = if (blockByDefault) AddressSet.of(dnsServers) else AddressSet.EMPTY
    internal val needsUid = rules.any { it.uid >= 0 }
    internal val needsNames = rules.any { it.host != null }

    /** Outbound block rules on a host name alone also answer its DNS queries with 0.0.0.0. */
    private val blockedHosts = outboundRules.filter { it.block && it.uid < 0 && it.protocols == null && it.ports == null && it.host != null }
        .map { it.host!! }
    internal val dohHost: String? = source.dohUrl?.let { runCatching { java.net.URI(it).host?.lowercase() }.getOrNull() }
    /** The configured DoH server stays reachable when DoH servers are blocked. */
    private val allow = DomainSet.of(source.allowlist + listOfNotNull(dohHost.takeIf { source.blockDoh }))
    private val deny = DomainSet.Builder().apply {
        source.denylist.forEach(::add)
        blockedHosts.forEach(::add)
        if (source.blockLists) addAll(blocklist)
        if (source.blockDoh) DohServers.NAMES.forEach(::add)
    }.build()

    /**
     * Addresses of the DoH servers refused on port 443, without the providers the user allows or
     * that serve the configured DoH URL (by name, or by address for an https://1.1.1.1/... URL).
     */
    internal val dohAddresses: AddressSet = if (!source.blockDoh) AddressSet.EMPTY else {
        val dohAddress = dohHost?.let(AddressSet::key)
        AddressSet.of(
            DohServers.PROVIDERS.filterNot { provider ->
                provider.names.any { allow.covers(it) || (dohHost != null && Domains.coveredBy(dohHost, it)) } ||
                    (dohAddress != null && provider.addresses.any { AddressSet.key(it) == dohAddress })
            }.flatMap { it.addresses },
        )
    }

    /** Whether the filter answers or forwards DNS queries itself. */
    internal val filtersDns = deny.size > 0 || source.dohUrl != null

    internal fun blocks(name: String) = !allow.covers(name) && deny.covers(name)

    /** Per flow verdicts; a new policy starts empty, so existing flows are judged again. */
    internal val verdicts = ConcurrentHashMap<FlowKey, Boolean>()
}

/** Both ends and the protocol of a flow, local first, IPv4 mapped into IPv6. */
internal data class FlowKey(val localHi: Long, val localLo: Long, val remoteHi: Long, val remoteLo: Long, val ports: Long)

/** Address -> the names it was looked up by, from the DNS answers that went through the filter. */
class DnsCache(private val now: () -> Long = System::currentTimeMillis) {
    private class Entry(val names: Set<String>, val expires: Long)
    private val entries = ConcurrentHashMap<Pair<Long, Long>, Entry>()

    fun put(address: ByteArray, names: Set<String>, ttlSeconds: Int) {
        if (entries.size > MAX) prune()
        val key = key(address) ?: return
        val ttl = ttlSeconds.coerceIn(MIN_TTL, MAX_TTL) * 1000L
        val merged = entries[key]?.takeIf { it.expires > now() }?.names?.plus(names) ?: names.toSet()
        entries[key] = Entry(merged, now() + ttl)
    }

    fun names(hi: Long, lo: Long): Set<String> = entries[hi to lo]?.takeIf { it.expires > now() }?.names ?: emptySet()

    private fun prune() {
        val time = now()
        entries.entries.removeIf { it.value.expires <= time }
        if (entries.size > MAX) entries.clear()
    }

    private fun key(address: ByteArray): Pair<Long, Long>? = when (address.size) {
        4 -> 0L to ((0xFFFFL shl 32) or (java.nio.ByteBuffer.wrap(address).int.toLong() and 0xFFFFFFFFL))
        16 -> java.nio.ByteBuffer.wrap(address).let { it.long to it.long }
        else -> null
    }

    private companion object {
        const val MAX = 50_000
        /** Apps keep using an address longer than its TTL says. */
        const val MIN_TTL = 300
        const val MAX_TTL = 86_400
    }
}

/** What to do with one packet. */
sealed interface Verdict {
    data object Forward : Verdict
    data object Drop : Verdict
    /** Write this to the tun instead (a DNS answer or a TCP reset). */
    class Reply(val packet: ByteArray) : Verdict
    /** Send this DNS query to the DoH server; [packet] is a copy of the whole IP packet. */
    class Resolve(val packet: ByteArray, val length: Int) : Verdict
}

/** The per-packet decisions (design 7.3, 7.4), free of Android for tests; [outbound] and [inbound] each run on their own thread. */
class PacketFilter(
    @Volatile var policy: CompiledPolicy,
    private val uids: UidResolver,
    val names: DnsCache = DnsCache(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private enum class Decision { ALLOW, BLOCK, WAIT }

    private val outView = PacketView()
    private val inView = PacketView()
    /** Flows this device started, for telling replies from new inbound connections. */
    private val started = ConcurrentHashMap<FlowKey, Long>()
    /** Flows whose owner Android could not name yet, with when that was first seen. */
    private val ownerUnknownSince = ConcurrentHashMap<FlowKey, Long>()
    /** Until a lookup succeeds once, assume the device cannot do them and never hold packets back. */
    @Volatile private var ownerLookupsWork = false

    @Volatile var dropped = 0L; private set
    @Volatile var blockedQueries = 0L; private set

    /** A packet from an app, on its way to the engine. */
    fun outbound(buf: ByteArray, length: Int): Verdict {
        val p = outView
        if (!p.parse(buf, length)) return Verdict.Forward
        val policy = policy
        if (policy.judgesInbound && p.hasPorts) {
            if (started.size > MAX_FLOWS) started.clear()
            started[flowKey(p, outbound = true)] = 0L
        }
        if (policy.judgesOutbound) {
            when (decide(p, policy, outbound = true)) {
                Decision.ALLOW -> Unit
                Decision.BLOCK -> {
                    dropped++
                    return if (p.protocol == Proto.TCP && p.l4 >= 0 && p.tcpFlags and PacketView.TCP_RST == 0) Verdict.Reply(PacketBuilder.tcpReset(p)) else Verdict.Drop
                }
                Decision.WAIT -> { // dropped silently: the app sends it again, and is judged again
                    dropped++
                    return Verdict.Drop
                }
            }
        }
        // DoH servers built into an app by address: no lookup to answer, so refuse HTTPS to them.
        // QUIC is dropped, and browsers fall back to TCP, which gets a reset.
        if (policy.dohAddresses.size > 0 && p.hasPorts && p.dstPort == DohServers.HTTPS_PORT &&
            policy.dohAddresses.contains(p.addressHi(source = false), p.addressLo(source = false))
        ) {
            dropped++
            return if (p.protocol == Proto.TCP && p.l4 >= 0 && p.tcpFlags and PacketView.TCP_RST == 0) Verdict.Reply(PacketBuilder.tcpReset(p)) else Verdict.Drop
        }
        // Blocklists and host rules only see DNS over UDP port 53. DNS over TLS or over TCP would
        // get past them: refuse both, Android's resolver then uses UDP.
        if ((policy.filtersDns || policy.needsNames) && p.hasPorts) {
            if (p.dstPort == DOT_PORT || (p.dstPort == 53 && p.protocol == Proto.TCP)) {
                dropped++
                return if (p.protocol == Proto.TCP) Verdict.Reply(PacketBuilder.tcpReset(p)) else Verdict.Drop
            }
            if (policy.filtersDns && p.protocol == Proto.UDP && p.dstPort == 53) return dns(p, policy)
        }
        return Verdict.Forward
    }

    /** A packet from the engine, on its way to an app. */
    fun inbound(buf: ByteArray, length: Int): Verdict {
        val p = inView
        if (!p.parse(buf, length)) return Verdict.Forward
        val policy = policy
        if (policy.needsNames && p.protocol == Proto.UDP && p.srcPort == 53 && p.udpPayload >= 0) {
            remember(buf, p.udpPayload, p.udpPayloadLength)
        }
        if (policy.judgesInbound && isNewInbound(p) && decide(p, policy, outbound = false) != Decision.ALLOW) {
            dropped++
            return Verdict.Drop
        }
        return Verdict.Forward
    }

    /** Feeds a DNS answer (from the engine or the DoH server) to the host name rules. */
    fun remember(b: ByteArray, offset: Int, length: Int) {
        Dns.answers(b, offset, length) { address, names, ttl -> this.names.put(address, names, ttl) }
    }

    private fun dns(p: PacketView, policy: CompiledPolicy): Verdict {
        val at = p.udpPayload
        val q = Dns.question(p.buf, at, p.udpPayloadLength) ?: return Verdict.Forward
        if (policy.source.blockDoh && Domains.coveredBy(q.name, DohServers.FIREFOX_CANARY)) {
            blockedQueries++
            return Verdict.Reply(PacketBuilder.udpReply(p, Dns.errorAnswer(p.buf, at, q, Dns.RCODE_NXDOMAIN)))
        }
        if (policy.blocks(q.name)) {
            blockedQueries++
            return Verdict.Reply(PacketBuilder.udpReply(p, Dns.blockedAnswer(p.buf, at, q)))
        }
        // The DoH server's own name goes to the tun's DNS, or DoH could never start.
        if (policy.source.dohUrl != null && q.name != policy.dohHost) return Verdict.Resolve(p.buf.copyOf(p.length), p.length)
        return Verdict.Forward
    }

    private fun isNewInbound(p: PacketView): Boolean = when (p.protocol) {
        Proto.TCP -> p.l4 >= 0 && p.tcpFlags and (PacketView.TCP_SYN or PacketView.TCP_ACK) == PacketView.TCP_SYN
        Proto.UDP -> p.l4 >= 0 && !started.containsKey(flowKey(p, outbound = false))
        Proto.ICMP -> p.l4 >= 0 && p.buf[p.l4].toInt() == 8          // echo request
        Proto.ICMPV6 -> p.l4 >= 0 && p.buf[p.l4].toInt() and 0xFF == 128
        else -> false
    }

    private fun decide(p: PacketView, policy: CompiledPolicy, outbound: Boolean): Decision {
        // Each direction has its own rules, so its own verdict: a blocked inbound packet says nothing about replies.
        val key = flowKey(p, outbound).let { if (outbound) it else it.copy(ports = it.ports or INBOUND) }
        policy.verdicts[key]?.let { return if (it) Decision.ALLOW else Decision.BLOCK }
        val rules = if (outbound) policy.outboundRules else policy.inboundRules
        val remote = if (outbound) p.dstAddress() else p.srcAddress()
        val remotePort = if (outbound) p.dstPort else p.srcPort
        var uid = UNKNOWN
        var hostNames: Set<String>? = null
        var verdict = true
        var matched = false
        for (rule in rules) {
            if (rule.protocols != null && p.protocol !in rule.protocols) continue
            if (rule.ports != null && (!p.hasPorts || rule.ports.none { remotePort in it })) continue
            if (rule.network != null && !rule.network.contains(remote)) continue
            if (rule.host != null) {
                val known = hostNames ?: names.names(key.remoteHi, key.remoteLo).also { hostNames = it }
                if (known.none { Domains.coveredBy(it, rule.host) }) continue
            }
            if (rule.uid >= 0) {
                if (uid == UNKNOWN) uid = lookUpUid(p, outbound)
                // An app rule cannot tell yet: hold the packet back rather than let it pass a rule
                // meant for it. Only briefly, in case Android never knows this flow's owner.
                if (uid == -1 && p.hasPorts && ownerLookupsWork && stillWaiting(key)) return Decision.WAIT
                if (uid != rule.uid) continue
            }
            verdict = !rule.block
            matched = true
            break
        }
        if (!matched && policy.blockByDefault) {
            verdict = false
            if (outbound) {
                // Lookups to the tun's DNS, so name rules and DoH keep working.
                if (remotePort == 53 && p.hasPorts && policy.dnsAddresses.contains(key.remoteHi, key.remoteLo)) {
                    verdict = true
                } else if (policy.ownUid >= 0) {
                    // This app's own traffic: health checks, DoH, blocklist downloads.
                    if (uid == UNKNOWN) uid = lookUpUid(p, outbound)
                    if (uid == -1 && p.hasPorts && ownerLookupsWork && stillWaiting(key)) return Decision.WAIT
                    verdict = uid == policy.ownUid
                }
            }
        }
        if (uid >= 0) {
            ownerLookupsWork = true
            ownerUnknownSince.remove(key)
        }
        // Only cache a verdict that would not change: no answer from the uid lookup may mean "too early".
        if (policy.verdicts.size > MAX_FLOWS) policy.verdicts.clear()
        if (uid != -1) policy.verdicts[key] = verdict
        return if (verdict) Decision.ALLOW else Decision.BLOCK
    }

    private fun stillWaiting(key: FlowKey): Boolean {
        if (ownerUnknownSince.size > MAX_FLOWS) ownerUnknownSince.clear()
        val time = now()
        return time - ownerUnknownSince.getOrPut(key) { time } < OWNER_GRACE_MS
    }

    private fun lookUpUid(p: PacketView, outbound: Boolean): Int {
        if (!p.hasPorts) return -1 // the lookup only knows TCP and UDP sockets
        val local = if (outbound) p.srcAddress() else p.dstAddress()
        val remote = if (outbound) p.dstAddress() else p.srcAddress()
        val localPort = if (outbound) p.srcPort else p.dstPort
        val remotePort = if (outbound) p.dstPort else p.srcPort
        return try {
            uids.uid(p.protocol, local, localPort, remote, remotePort)
        } catch (_: RuntimeException) {
            -1
        }
    }

    private fun flowKey(p: PacketView, outbound: Boolean): FlowKey {
        val localPort = if (outbound) p.srcPort else p.dstPort
        val remotePort = if (outbound) p.dstPort else p.srcPort
        return FlowKey(
            p.addressHi(source = outbound), p.addressLo(source = outbound),
            p.addressHi(source = !outbound), p.addressLo(source = !outbound),
            (p.protocol.toLong() shl 32) or (localPort.toLong() shl 16) or remotePort.toLong(),
        )
    }

    private companion object {
        const val UNKNOWN = Int.MIN_VALUE
        /** Marks an inbound verdict's key, above the protocol and ports. */
        const val INBOUND = 1L shl 40
        const val DOT_PORT = 853
        const val MAX_FLOWS = 65_536
        /** Covers a TCP SYN's first two retransmissions (1 s, then 2 s more). */
        const val OWNER_GRACE_MS = 3_500L
    }
}
