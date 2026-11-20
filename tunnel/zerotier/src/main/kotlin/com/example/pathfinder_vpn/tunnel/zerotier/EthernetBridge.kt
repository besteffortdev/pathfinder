package com.example.pathfinder_vpn.tunnel.zerotier

/**
 * Between the tun (IP packets) and a ZeroTier network (Ethernet frames). Pure.
 *
 * Outgoing packets get the MAC of their next hop: broadcast and multicast MACs by rule, the
 * peers of ZeroTier's RFC4193 and 6PLANE addresses from the address itself (it embeds the
 * peer's ZeroTier address), everyone else through ARP (IPv4) or neighbor discovery (IPv6), with
 * the packets held until the answer comes. ZeroTier carries ARP requests to the multicast group
 * of the address asked for, so each of our IPv4 addresses has its group ([multicastGroups]).
 *
 * Neighbor solicitations are never sent for RFC4193/6PLANE targets: the core would answer them
 * itself from a thread of its own. Nothing is ever sent to our own MAC either (the core hands
 * those back from a thread too, with a buffer it no longer owns).
 *
 * Thread-safe. [network] and [tun] are called outside the lock: the core may call back into
 * [fromNetwork] from inside [network], on this or another thread.
 */
internal class EthernetBridge(
    private val networkId: Long,
    private val network: (destMac: Long, etherType: Int, frame: ByteArray, length: Int) -> Unit,
    private val tun: (packet: ByteArray, offset: Int, length: Int) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Our side: MAC, addresses (with prefixes), and the gateways of pushed routes. */
    data class Interface(
        val mac: Long,
        val addresses: List<IpPrefix>,
        val routes: List<NetworkConfig.Route> = emptyList(),
    )

    private class Neighbor(val mac: Long, val at: Long)

    private class Pending(val packets: ArrayDeque<ByteArray> = ArrayDeque(), var askedAt: Long? = null, var since: Long)

    private val lock = Any()
    @Volatile private var self = Interface(0, emptyList())
    private val neighbors = HashMap<Key, Neighbor>()
    private val pending = HashMap<Key, Pending>()

    /** An IP address as a map key. */
    private class Key(val bytes: ByteArray) {
        override fun equals(other: Any?) = other is Key && bytes.contentEquals(other.bytes)
        override fun hashCode() = bytes.contentHashCode()
    }

    fun configure(value: Interface) {
        synchronized(lock) {
            self = value
            // Neighbors outside the new subnets would be wrong now; the rest stays valid.
            neighbors.keys.removeAll { key -> value.addresses.none { it.contains(key.bytes) } }
            pending.keys.removeAll { key -> value.addresses.none { it.contains(key.bytes) } }
        }
    }

    /** (MAC, ADI) multicast groups to subscribe: ARP per IPv4 address, solicited-node per IPv6 address. */
    fun multicastGroups(value: Interface = self): List<Pair<Long, Long>> = value.addresses.map { a ->
        if (!a.v6) {
            BROADCAST to ipv4Value(a.bytes)
        } else {
            val b = a.bytes
            (0x3333ff000000L or (u(b[13]) shl 16) or (u(b[14]) shl 8) or u(b[15])) to 0L
        }
    }.distinct()

    // --- From the tun -------------------------------------------------------------------------

    fun fromTun(packet: ByteArray, length: Int) {
        if (length < 20) return
        val out = ArrayList<Frame>(1)
        when (u(packet[0]).toInt() shr 4) {
            4 -> ipv4(packet, length, out)
            6 -> if (length >= 40) ipv6(packet, length, out)
        }
        out.forEach { network(it.dest, it.etherType, it.data, it.data.size) }
    }

    private class Frame(val dest: Long, val etherType: Int, val data: ByteArray)

    private fun ipv4(packet: ByteArray, length: Int, out: MutableList<Frame>) {
        val me = self
        val dest = packet.copyOfRange(16, 20)
        val copy = packet.copyOf(length)
        val d0 = u(dest[0]).toInt()
        when {
            d0 in 224..239 -> out += Frame(0x01005e000000L or (ipv4Value(dest) and 0x7fffff), ETHERTYPE_IPV4, copy)
            dest.all { it == 0xff.toByte() } || me.addresses.any { !it.v6 && it.bits < 31 && it.broadcast.contentEquals(dest) } ->
                out += Frame(BROADCAST, ETHERTYPE_IPV4, copy)
            else -> {
                val hop = nextHop(me, dest) ?: return
                resolve(me, hop, copy, ETHERTYPE_IPV4, out)
            }
        }
    }

    private fun ipv6(packet: ByteArray, length: Int, out: MutableList<Frame>) {
        val me = self
        val dest = packet.copyOfRange(24, 40)
        val copy = packet.copyOf(length)
        if (u(dest[0]).toInt() == 0xff) {
            out += Frame(0x333300000000L or ipv4Value(dest.copyOfRange(12, 16)), ETHERTYPE_IPV6, copy)
            return
        }
        embeddedMac(me, dest)?.let { mac ->
            if (mac != me.mac) out += Frame(mac, ETHERTYPE_IPV6, copy)
            return
        }
        val hop = nextHop(me, dest) ?: return
        resolve(me, hop, copy, ETHERTYPE_IPV6, out)
    }

    /** The destination itself when on one of our subnets, else the gateway of the best route; null: no way there. */
    private fun nextHop(me: Interface, dest: ByteArray): ByteArray? {
        if (me.addresses.any { it.contains(dest) }) return dest
        val route = me.routes.filter { it.target.contains(dest) }.maxByOrNull { it.target.bits } ?: return null
        return route.via?.takeIf { it.size == dest.size } ?: dest
    }

    private fun resolve(me: Interface, hop: ByteArray, packet: ByteArray, etherType: Int, out: MutableList<Frame>) {
        if (me.addresses.any { it.bytes.contentEquals(hop) }) return // to ourselves: the tun never sends that
        val now = clock()
        val key = Key(hop)
        synchronized(lock) {
            val known = neighbors[key]
            if (known != null && now - known.at < NEIGHBOR_TTL_MS) {
                out += Frame(known.mac, etherType, packet)
                return
            }
            val wait = pending.getOrPut(key) { Pending(since = now) }
            // Held too long: the neighbor did not answer, start over rather than send late packets.
            if (now - wait.since > HOLD_MS) {
                wait.packets.clear()
                wait.since = now
            }
            if (wait.packets.size >= MAX_HELD) wait.packets.removeFirst()
            wait.packets.addLast(packet)
            if (pending.size > MAX_PENDING) pending.entries.minByOrNull { it.value.since }?.let { pending.remove(it.key) }
            wait.askedAt?.let { if (now - it < ASK_INTERVAL_MS) return }
            wait.askedAt = now
        }
        val ask = if (hop.size == 4) arpRequest(me, hop) else neighborSolicitation(me, hop)
        ask?.let { out += it }
    }

    // --- From the network ---------------------------------------------------------------------

    fun fromNetwork(sourceMac: Long, destMac: Long, etherType: Int, data: ByteArray) {
        val out = ArrayList<Frame>(1)
        val deliver = when (etherType) {
            ETHERTYPE_ARP -> {
                arp(sourceMac, data, out)
                false
            }
            ETHERTYPE_IPV4 -> {
                if (data.size >= 20) learn(data.copyOfRange(12, 16), sourceMac, out)
                data.size >= 20
            }
            ETHERTYPE_IPV6 -> data.size >= 40 && !neighborDiscovery(sourceMac, data, out)
            else -> false
        }
        out.forEach { network(it.dest, it.etherType, it.data, it.data.size) }
        if (deliver) tun(data, 0, data.size)
    }

    private fun arp(sourceMac: Long, data: ByteArray, out: MutableList<Frame>) {
        if (data.size < 28 || u16(data, 0) != 1 || u16(data, 2) != ETHERTYPE_IPV4 || u(data[4]) != 6L || u(data[5]) != 4L) return
        val op = u16(data, 6)
        val senderMac = mac(data, 8)
        val senderIp = data.copyOfRange(14, 18)
        val targetIp = data.copyOfRange(24, 28)
        learn(senderIp, senderMac, out)
        val me = self
        if (op == 1 && me.addresses.any { !it.v6 && it.bytes.contentEquals(targetIp) }) {
            val reply = ByteArray(28)
            put16(reply, 0, 1); put16(reply, 2, ETHERTYPE_IPV4); reply[4] = 6; reply[5] = 4; put16(reply, 6, 2)
            putMac(reply, 8, me.mac); targetIp.copyInto(reply, 14)
            putMac(reply, 18, senderMac); senderIp.copyInto(reply, 24)
            out += Frame(senderMac, ETHERTYPE_ARP, reply)
        }
    }

    /** True when the packet was neighbor discovery (consumed here, never given to the tun). */
    private fun neighborDiscovery(sourceMac: Long, data: ByteArray, out: MutableList<Frame>): Boolean {
        if (u(data[6]) != ICMPV6 || data.size < 64) return false
        val type = u(data[40]).toInt()
        if (type != NS && type != NA) return false
        val target = data.copyOfRange(48, 64)
        val option = linkLayerOption(data, if (type == NS) 1 else 2)
        if (type == NA) {
            learn(target, option ?: sourceMac, out)
            return true
        }
        val source = data.copyOfRange(8, 24)
        val me = self
        if (source.any { it != 0.toByte() }) option?.let { learn(source, it, out) }
        val mine = me.addresses.firstOrNull { it.v6 && it.bytes.contentEquals(target) }
        if (mine != null && source.any { it != 0.toByte() }) {
            out += Frame(sourceMac, ETHERTYPE_IPV6, neighborAdvertisement(me.mac, target, source))
        }
        return true
    }

    private fun learn(ip: ByteArray, mac: Long, out: MutableList<Frame>) {
        val me = self
        if (mac == me.mac || mac and MULTICAST_BIT != 0L || me.addresses.none { it.contains(ip) }) return
        if (me.addresses.any { it.bytes.contentEquals(ip) }) return
        val held = synchronized(lock) {
            neighbors[Key(ip)] = Neighbor(mac, clock())
            if (neighbors.size > MAX_NEIGHBORS) neighbors.entries.minByOrNull { it.value.at }?.let { neighbors.remove(it.key) }
            pending.remove(Key(ip))?.packets
        }
        held?.forEach { out += Frame(mac, if (ip.size == 4) ETHERTYPE_IPV4 else ETHERTYPE_IPV6, it) }
    }

    // --- Building ARP and NDP -----------------------------------------------------------------

    private fun arpRequest(me: Interface, target: ByteArray): Frame? {
        val source = me.addresses.firstOrNull { !it.v6 && it.contains(target) } ?: me.addresses.firstOrNull { !it.v6 } ?: return null
        val request = ByteArray(28)
        put16(request, 0, 1); put16(request, 2, ETHERTYPE_IPV4); request[4] = 6; request[5] = 4; put16(request, 6, 1)
        putMac(request, 8, me.mac); source.bytes.copyInto(request, 14)
        target.copyInto(request, 24)
        return Frame(BROADCAST, ETHERTYPE_ARP, request)
    }

    private fun neighborSolicitation(me: Interface, target: ByteArray): Frame? {
        val source = me.addresses.firstOrNull { it.v6 && it.contains(target) } ?: me.addresses.firstOrNull { it.v6 } ?: return null
        val dest = byteArrayOf(0xff.toByte(), 0x02, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0xff.toByte(), target[13], target[14], target[15])
        val icmp = ByteArray(32)
        icmp[0] = NS.toByte()
        target.copyInto(icmp, 8)
        icmp[24] = 1; icmp[25] = 1; putMac(icmp, 26, me.mac)
        val mac = 0x3333ff000000L or (u(target[13]) shl 16) or (u(target[14]) shl 8) or u(target[15])
        return Frame(mac, ETHERTYPE_IPV6, ipv6Packet(source.bytes, dest, icmp))
    }

    private fun neighborAdvertisement(mac: Long, target: ByteArray, dest: ByteArray): ByteArray {
        val icmp = ByteArray(32)
        icmp[0] = NA.toByte()
        icmp[4] = 0x60 // solicited, override
        target.copyInto(icmp, 8)
        icmp[24] = 2; icmp[25] = 1; putMac(icmp, 26, mac)
        return ipv6Packet(target, dest, icmp)
    }

    /** An IPv6 packet carrying [icmp] (checksum filled in), hop limit 255 as NDP requires. */
    private fun ipv6Packet(source: ByteArray, dest: ByteArray, icmp: ByteArray): ByteArray {
        val packet = ByteArray(40 + icmp.size)
        packet[0] = 0x60
        put16(packet, 4, icmp.size)
        packet[6] = ICMPV6.toByte()
        packet[7] = 0xff.toByte()
        source.copyInto(packet, 8)
        dest.copyInto(packet, 24)
        icmp.copyInto(packet, 40)
        put16(packet, 42, icmpv6Checksum(source, dest, icmp))
        return packet
    }

    private fun linkLayerOption(data: ByteArray, type: Int): Long? {
        var at = 64
        while (at + 8 <= data.size) {
            val length = u(data[at + 1]).toInt() * 8
            if (length == 0) return null
            if (u(data[at]).toInt() == type && length >= 8) return mac(data, at + 2)
            at += length
        }
        return null
    }

    /**
     * The peer's MAC when [dest] is a ZeroTier RFC4193 (fdNN..NN:NN99:93DD:DDDD:DDDD /88) or
     * 6PLANE (fcXX:XXXX:XXDD:DDDD:DDDD:: /40) address of the same prefix as one of ours: the
     * address embeds the peer's ZeroTier address.
     */
    private fun embeddedMac(me: Interface, dest: ByteArray): Long? {
        for (a in me.addresses) {
            if (!a.v6) continue
            val b = a.bytes
            val embedded = when {
                a.bits == 88 && u(b[0]) == 0xfdL && u(b[9]) == 0x99L && u(b[10]) == 0x93L && (0 until 11).all { dest[it] == b[it] } -> 11
                a.bits == 40 && u(b[0]) == 0xfcL && sixplanePrefix(b) && (0 until 5).all { dest[it] == b[it] } -> 5
                else -> continue
            }
            var address = 0L
            for (i in 0 until 5) address = (address shl 8) or u(dest[embedded + i])
            return macFor(address, networkId)
        }
        return null
    }

    private fun sixplanePrefix(b: ByteArray): Boolean {
        val nwid32 = (networkId xor (networkId ushr 32)) and 0xffffffffL
        return u(b[1]) == (nwid32 ushr 24) and 0xff && u(b[2]) == (nwid32 ushr 16) and 0xff &&
            u(b[3]) == (nwid32 ushr 8) and 0xff && u(b[4]) == nwid32 and 0xff
    }

    companion object {
        const val ETHERTYPE_IPV4 = 0x0800
        const val ETHERTYPE_ARP = 0x0806
        const val ETHERTYPE_IPV6 = 0x86dd
        const val BROADCAST = 0xffffffffffffL
        private const val MULTICAST_BIT = 0x010000000000L
        private const val ICMPV6 = 58L
        private const val NS = 135
        private const val NA = 136
        const val NEIGHBOR_TTL_MS = 10 * 60_000L
        const val ASK_INTERVAL_MS = 1_000L
        const val HOLD_MS = 3_000L
        private const val MAX_HELD = 16
        private const val MAX_PENDING = 256
        private const val MAX_NEIGHBORS = 4096

        /** ZeroTier's MAC for a member (node/MAC.hpp `fromAddress`). */
        fun macFor(address: Long, networkId: Long): Long {
            var first = ((networkId and 0xfe) or 0x02).toInt()
            if (first == 0x52) first = 0x32
            var m = (first.toLong() shl 40) or (address and 0xffffffffffL)
            m = m xor (((networkId ushr 8) and 0xff) shl 32)
            m = m xor (((networkId ushr 16) and 0xff) shl 24)
            m = m xor (((networkId ushr 24) and 0xff) shl 16)
            m = m xor (((networkId ushr 32) and 0xff) shl 8)
            m = m xor ((networkId ushr 40) and 0xff)
            return m
        }

        fun icmpv6Checksum(source: ByteArray, dest: ByteArray, icmp: ByteArray): Int {
            var sum = 0L
            fun add(bytes: ByteArray) {
                var i = 0
                while (i + 1 < bytes.size) {
                    sum += (u(bytes[i]) shl 8) or u(bytes[i + 1])
                    i += 2
                }
                if (i < bytes.size) sum += u(bytes[i]) shl 8
            }
            add(source)
            add(dest)
            sum += icmp.size.toLong() + ICMPV6
            val zeroed = icmp.copyOf().also { it[2] = 0; it[3] = 0 }
            add(zeroed)
            while (sum ushr 16 != 0L) sum = (sum and 0xffff) + (sum ushr 16)
            return (sum.inv() and 0xffff).toInt()
        }

        private fun u(b: Byte) = (b.toInt() and 0xff).toLong()
        private fun u16(b: ByteArray, at: Int) = ((b[at].toInt() and 0xff) shl 8) or (b[at + 1].toInt() and 0xff)
        private fun put16(b: ByteArray, at: Int, value: Int) {
            b[at] = (value ushr 8).toByte()
            b[at + 1] = value.toByte()
        }
        private fun ipv4Value(b: ByteArray) = (u(b[0]) shl 24) or (u(b[1]) shl 16) or (u(b[2]) shl 8) or u(b[3])
        private fun mac(b: ByteArray, at: Int): Long {
            var m = 0L
            for (i in 0 until 6) m = (m shl 8) or u(b[at + i])
            return m
        }
        private fun putMac(b: ByteArray, at: Int, mac: Long) {
            for (i in 0 until 6) b[at + i] = (mac ushr (40 - 8 * i)).toByte()
        }
    }
}
