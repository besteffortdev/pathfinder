package com.pathfinder.vpn.tunnel.packet

import com.pathfinder.vpn.core.model.FilterPolicy
import com.pathfinder.vpn.core.model.FirewallRule
import com.pathfinder.vpn.core.model.FirewallRule.Action.ALLOW
import com.pathfinder.vpn.core.model.FirewallRule.Action.BLOCK
import com.pathfinder.vpn.tunnel.packet.TestPackets.dnsQuery
import com.pathfinder.vpn.tunnel.packet.TestPackets.dnsResponse
import com.pathfinder.vpn.tunnel.packet.TestPackets.ip4
import com.pathfinder.vpn.tunnel.packet.TestPackets.ip6
import com.pathfinder.vpn.tunnel.packet.TestPackets.tcp
import com.pathfinder.vpn.tunnel.packet.TestPackets.udp
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PacketFilterTest {
    private val apps = mapOf("com.example.browser" to 10_100, "com.example.game" to 10_200)
    private var owner = 10_100
    private var lookups = 0
    private val uids = UidResolver { _, _, _, _, _ -> lookups++; owner }

    private var clock = 0L

    private fun filter(policy: FilterPolicy, blocklist: DomainSet = DomainSet.EMPTY) =
        PacketFilter(CompiledPolicy(policy, blocklist) { apps[it] }, uids, now = { clock })

    private fun rule(id: String, action: FirewallRule.Action, block: FirewallRule.() -> FirewallRule = { this }) =
        FirewallRule(id, action = action).block()

    private fun query(name: String, type: Int = Dns.TYPE_A) = ip4("10.0.0.2", "10.0.0.1", Proto.UDP, udp(40000, 53, dnsQuery(0x1234, name, type)))

    private fun Verdict.reply(): PacketView {
        assertTrue(this is Verdict.Reply, "expected a reply, got $this")
        val packet = (this as Verdict.Reply).packet
        return PacketView().also { assertTrue(it.parse(packet, packet.size)) }
    }

    /** IP header and UDP/TCP checksums of a packet the filter built are valid. */
    private fun assertChecksums(p: PacketView) {
        val l4Length = p.length - p.l4
        val pseudo = if (p.version == 4) {
            assertEquals(0, PacketBuilder.fold(PacketBuilder.add(0, p.buf, 0, 20)))
            PacketBuilder.add(0, p.buf, 12, 8) + p.protocol + l4Length
        } else {
            PacketBuilder.add(0, p.buf, 8, 32) + l4Length + p.protocol
        }
        assertEquals(0, PacketBuilder.fold(PacketBuilder.add(pseudo, p.buf, p.l4, l4Length)))
    }

    @Test
    fun `blocked names get 0_0_0_0 locally, the allowlist wins, other names go on`() {
        val f = filter(FilterPolicy(denylist = listOf("ads.example.com"), allowlist = listOf("ok.ads.example.com")))

        val blocked = query("tracker.ads.example.com")
        val reply = f.outbound(blocked, blocked.size).reply()
        assertChecksums(reply)
        assertEquals(53, reply.srcPort)
        assertEquals(40000, reply.dstPort)
        assertArrayEquals(byteArrayOf(10, 0, 0, 1), reply.srcAddress())
        val dns = reply.buf.copyOfRange(reply.udpPayload, reply.length)
        assertEquals(0x1234, ((dns[0].toInt() and 0xFF) shl 8) or (dns[1].toInt() and 0xFF))
        assertEquals(1, dns[7].toInt()) // one answer
        assertArrayEquals(ByteArray(4), dns.copyOfRange(dns.size - 4, dns.size))

        val allowed = query("ok.ads.example.com")
        assertEquals(Verdict.Forward, f.outbound(allowed, allowed.size))
        val other = query("example.com")
        assertEquals(Verdict.Forward, f.outbound(other, other.size))
        assertEquals(1L, f.blockedQueries)
    }

    @Test
    fun `IPv6 AAAA queries get an empty address and other types no records`() {
        val f = filter(FilterPolicy(denylist = listOf("ads.example.com")))
        val packet = ip6("fd00::2", "fd00::1", Proto.UDP, udp(40000, 53, dnsQuery(7, "ads.example.com", Dns.TYPE_AAAA)))
        val reply = f.outbound(packet, packet.size).reply()
        assertChecksums(reply)
        val dns = reply.buf.copyOfRange(reply.udpPayload, reply.length)
        assertArrayEquals(ByteArray(16), dns.copyOfRange(dns.size - 16, dns.size))

        val https = query("ads.example.com", type = 65)
        val noData = f.outbound(https, https.size).reply()
        assertEquals(0, noData.buf[noData.udpPayload + 7].toInt()) // no answers
        assertEquals(0x80, noData.buf[noData.udpPayload + 3].toInt() and 0xFF) // NOERROR
    }

    @Test
    fun `blocking DoH refuses HTTPS to well-known DoH addresses, except the configured and allowed providers`() {
        val f = filter(FilterPolicy(blockDoh = true, dohUrl = "https://dns.adguard-dns.com/dns-query", allowlist = listOf("dns.quad9.net")))
        fun https(dst: String, proto: Int = Proto.TCP) =
            ip4("10.0.0.2", dst, proto, if (proto == Proto.TCP) tcp(40000, 443, PacketView.TCP_SYN) else udp(40000, 443, ByteArray(20)))

        val google = https("8.8.8.8")
        assertTrue(f.outbound(google, google.size).reply().tcpFlags and PacketView.TCP_RST != 0)
        val quic = https("1.1.1.1", Proto.UDP)
        assertEquals(Verdict.Drop, f.outbound(quic, quic.size))
        val v6 = ip6("fd00::2", "2606:4700:4700::1111", Proto.TCP, tcp(40000, 443, PacketView.TCP_SYN))
        assertTrue(f.outbound(v6, v6.size) is Verdict.Reply)

        // Plain DNS to them goes through the filter as usual; other ports and addresses pass.
        val plain = ip4("10.0.0.2", "8.8.8.8", Proto.UDP, udp(40000, 53, dnsQuery(1, "example.com", Dns.TYPE_A)))
        assertTrue(f.outbound(plain, plain.size) is Verdict.Resolve)
        val web = ip4("10.0.0.2", "8.8.8.8", Proto.TCP, tcp(40000, 80, PacketView.TCP_SYN))
        assertEquals(Verdict.Forward, f.outbound(web, web.size))
        val other = https("93.184.216.34")
        assertEquals(Verdict.Forward, f.outbound(other, other.size))

        // AdGuard serves the configured URL, Quad9 is allowed by name: both stay reachable.
        for (dst in listOf("94.140.14.14", "9.9.9.9", "149.112.112.112")) {
            val p = https(dst)
            assertEquals(Verdict.Forward, f.outbound(p, p.size), dst)
        }
        // A DoH URL with an address keeps its whole provider.
        val byAddress = filter(FilterPolicy(blockDoh = true, dohUrl = "https://1.1.1.1/dns-query"))
        for (dst in listOf("1.1.1.1", "1.0.0.1")) {
            val p = https(dst)
            assertEquals(Verdict.Forward, byAddress.outbound(p, p.size), dst)
        }
        assertTrue(byAddress.outbound(google, google.size) is Verdict.Reply)

        val off = filter(FilterPolicy(denylist = listOf("ads.example.com")))
        assertEquals(Verdict.Forward, off.outbound(google, google.size))
    }

    @Test
    fun `every DoH address is an IP literal`() {
        for (provider in DohServers.PROVIDERS) provider.addresses.forEach { assertTrue(AddressSet.key(it) != null, it) }
        assertEquals(null, AddressSet.key("dns.google"))
        val set = AddressSet.of(listOf("8.8.8.8", "2001:4860:4860::8888"))
        assertTrue(AddressSet.key("8.8.8.8")!! in set)
        assertTrue(AddressSet.key("2001:4860:4860::8888")!! in set)
        assertTrue(AddressSet.key("8.8.4.4")!! !in set)
    }

    @Test
    fun `blocking DoH answers well-known DoH servers as blocked, the canary NXDOMAIN, but keeps the configured one`() {
        val f = filter(FilterPolicy(blockDoh = true, dohUrl = "https://dns.adguard-dns.com/dns-query", allowlist = listOf("dns.quad9.net")))
        assertTrue(FilterPolicy(blockDoh = true).usesPacketFilter)
        for (name in listOf("dns.google", "chrome.cloudflare-dns.com", "abc123.dns.nextdns.io")) {
            val q = query(name)
            val dns = f.outbound(q, q.size).reply().let { it.buf.copyOfRange(it.udpPayload, it.length) }
            assertEquals(1, dns[7].toInt(), name) // answered 0.0.0.0
        }
        val canary = query("use-application-dns.net")
        val nx = f.outbound(canary, canary.size).reply()
        assertEquals(3, nx.buf[nx.udpPayload + 3].toInt() and 0x0F) // NXDOMAIN
        assertEquals(0, nx.buf[nx.udpPayload + 7].toInt())

        val own = query("dns.adguard-dns.com") // the configured DoH server resolves through the tun's DNS
        assertEquals(Verdict.Forward, f.outbound(own, own.size))
        val allowed = query("dns.quad9.net") // the user's allowlist still wins
        assertTrue(f.outbound(allowed, allowed.size) is Verdict.Resolve)

        val off = filter(FilterPolicy(denylist = listOf("ads.example.com")))
        val google = query("dns.google")
        assertEquals(Verdict.Forward, off.outbound(google, google.size))
        assertEquals(Verdict.Forward, off.outbound(canary, canary.size))
    }

    @Test
    fun `blocklists block their domains, DoH takes the rest except the DoH server's own name`() {
        val f = filter(
            FilterPolicy(blockLists = true, dohUrl = "https://dns.example.net/dns-query"),
            blocklist = DomainSet.of(listOf("doubleclick.example")),
        )
        assertTrue(query("x.doubleclick.example").let { f.outbound(it, it.size) } is Verdict.Reply)
        assertTrue(query("www.example.org").let { f.outbound(it, it.size) } is Verdict.Resolve)
        assertEquals(Verdict.Forward, query("dns.example.net").let { f.outbound(it, it.size) })
        // DNS over TLS would bypass all of this.
        val dot = ip4("10.0.0.2", "1.1.1.1", Proto.TCP, tcp(40001, 853, PacketView.TCP_SYN))
        assertTrue(f.outbound(dot, dot.size) is Verdict.Reply)
    }

    @Test
    fun `the first matching rule decides, and blocked TCP gets a reset`() {
        val f = filter(
            FilterPolicy(
                rules = listOf(
                    rule("allow-intranet", ALLOW) { copy(destination = "10.1.2.3") },
                    rule("block-net", BLOCK) { copy(destination = "10.1.0.0/16", protocol = FirewallRule.L4.TCP, ports = "443,8000-8100") },
                ),
            ),
        )
        val intranet = ip4("10.0.0.2", "10.1.2.3", Proto.TCP, tcp(40000, 443, PacketView.TCP_SYN))
        assertEquals(Verdict.Forward, f.outbound(intranet, intranet.size))

        val syn = ip4("10.0.0.2", "10.1.9.9", Proto.TCP, tcp(40000, 8080, PacketView.TCP_SYN, seq = 5000))
        val rst = f.outbound(syn, syn.size).reply()
        assertChecksums(rst)
        assertEquals(PacketView.TCP_RST or PacketView.TCP_ACK, rst.tcpFlags)
        assertEquals(5001, rst.u32(rst.l4 + 8)) // acknowledges the SYN
        assertEquals(8080, rst.srcPort)

        val otherPort = ip4("10.0.0.2", "10.1.9.9", Proto.TCP, tcp(40000, 22, PacketView.TCP_SYN))
        assertEquals(Verdict.Forward, f.outbound(otherPort, otherPort.size))
        val udp = ip4("10.0.0.2", "10.1.9.9", Proto.UDP, udp(40000, 443, ByteArray(10)))
        assertEquals(Verdict.Forward, f.outbound(udp, udp.size))
    }

    @Test
    fun `app rules use the connection owner, looked up once per flow`() {
        val f = filter(FilterPolicy(rules = listOf(rule("game", BLOCK) { copy(appPackage = "com.example.game") }, rule("gone", BLOCK) { copy(appPackage = "com.missing") })))
        val packet = ip4("10.0.0.2", "93.184.216.34", Proto.UDP, udp(40000, 3478, ByteArray(20)))
        owner = 10_100
        repeat(3) { assertEquals(Verdict.Forward, f.outbound(packet, packet.size)) }
        assertEquals(1, lookups)

        owner = 10_200
        val game = ip4("10.0.0.2", "93.184.216.34", Proto.UDP, udp(40001, 3478, ByteArray(20)))
        assertEquals(Verdict.Drop, f.outbound(game, game.size))

        // Unknown owner: not cached, asked again next time.
        owner = -1
        val unknown = ip4("10.0.0.2", "93.184.216.34", Proto.UDP, udp(40002, 3478, ByteArray(20)))
        f.outbound(unknown, unknown.size)
        f.outbound(unknown, unknown.size)
        assertEquals(4, lookups)
    }

    @Test
    fun `while Android cannot name a flow's owner, an app rule holds it back briefly instead of letting it pass`() {
        val f = filter(FilterPolicy(rules = listOf(rule("game", BLOCK) { copy(appPackage = "com.example.game") })))
        val unknown = ip4("10.0.0.2", "93.184.216.34", Proto.TCP, tcp(40002, 443, PacketView.TCP_SYN))

        // Lookups have never worked on this device: no point holding anything back.
        owner = -1
        assertEquals(Verdict.Forward, f.outbound(unknown, unknown.size))

        owner = 10_100
        val known = ip4("10.0.0.2", "93.184.216.34", Proto.TCP, tcp(40001, 443, PacketView.TCP_SYN))
        assertEquals(Verdict.Forward, f.outbound(known, known.size))

        owner = -1
        val fresh = ip4("10.0.0.2", "93.184.216.34", Proto.TCP, tcp(40003, 443, PacketView.TCP_SYN))
        assertEquals(Verdict.Drop, f.outbound(fresh, fresh.size)) // silently: the SYN is sent again
        clock += 1_000
        assertEquals(Verdict.Drop, f.outbound(fresh, fresh.size))
        owner = 10_200 // known now: the game's retransmission gets the reset
        assertTrue(f.outbound(fresh, fresh.size) is Verdict.Reply)

        owner = -1
        val never = ip4("10.0.0.2", "93.184.216.34", Proto.TCP, tcp(40004, 443, PacketView.TCP_SYN))
        assertEquals(Verdict.Drop, f.outbound(never, never.size))
        clock += 4_000 // never known: judged as before, without the app rule
        assertEquals(Verdict.Forward, f.outbound(never, never.size))

        // ICMP has no owner to look up: never held back.
        val ping = ip4("10.0.0.2", "93.184.216.34", Proto.ICMP, TestPackets.icmpEcho(request = true))
        assertEquals(Verdict.Forward, f.outbound(ping, ping.size))
    }

    @Test
    fun `DNS over TCP and over TLS are refused when blocklists or host rules depend on UDP DNS`() {
        val tcpDns = ip4("10.0.0.2", "10.0.0.1", Proto.TCP, tcp(40000, 53, PacketView.TCP_SYN))
        val dot = ip4("10.0.0.2", "1.1.1.1", Proto.TCP, tcp(40001, 853, PacketView.TCP_SYN))

        val hostRule = filter(FilterPolicy(rules = listOf(rule("t", BLOCK) { copy(destination = "telemetry.example.com") })))
        assertTrue(hostRule.outbound(tcpDns, tcpDns.size) is Verdict.Reply)
        assertTrue(hostRule.outbound(dot, dot.size) is Verdict.Reply)
        val udpDns = query("www.example.org") // goes on, and its answer feeds the host rules
        assertEquals(Verdict.Forward, hostRule.outbound(udpDns, udpDns.size))

        val denylist = filter(FilterPolicy(denylist = listOf("ads.example.com")))
        assertTrue(denylist.outbound(tcpDns, tcpDns.size) is Verdict.Reply)

        val addressRules = filter(FilterPolicy(rules = listOf(rule("n", BLOCK) { copy(destination = "192.0.2.0/24") })))
        assertEquals(Verdict.Forward, addressRules.outbound(tcpDns, tcpDns.size))
    }

    @Test
    fun `host name rules match the addresses DNS answers gave, through CNAMEs`() {
        val f = filter(FilterPolicy(rules = listOf(rule("telemetry", BLOCK) { copy(destination = "telemetry.example.com", ports = "443") })))
        val answer = ip4("10.0.0.1", "10.0.0.2", Proto.UDP, udp(53, 40000, dnsResponse(1, "eu.telemetry.example.com", "203.0.113.7", cname = "edge.cdn.example.net")))
        assertEquals(Verdict.Forward, f.inbound(answer, answer.size))

        val https = ip4("10.0.0.2", "203.0.113.7", Proto.TCP, tcp(40000, 443, PacketView.TCP_SYN))
        assertTrue(f.outbound(https, https.size) is Verdict.Reply)
        val elsewhere = ip4("10.0.0.2", "203.0.113.8", Proto.TCP, tcp(40000, 443, PacketView.TCP_SYN))
        assertEquals(Verdict.Forward, f.outbound(elsewhere, elsewhere.size))
    }

    @Test
    fun `inbound rules stop new connections from outside but not replies`() {
        val f = filter(FilterPolicy(rules = listOf(rule("no-inbound", BLOCK) { copy(direction = FirewallRule.Direction.INBOUND) })))
        val synIn = ip4("198.51.100.1", "10.0.0.2", Proto.TCP, tcp(5555, 22, PacketView.TCP_SYN))
        assertEquals(Verdict.Drop, f.inbound(synIn, synIn.size))
        val synAck = ip4("198.51.100.1", "10.0.0.2", Proto.TCP, tcp(443, 40000, PacketView.TCP_SYN or PacketView.TCP_ACK))
        assertEquals(Verdict.Forward, f.inbound(synAck, synAck.size))

        val udpOut = ip4("10.0.0.2", "198.51.100.1", Proto.UDP, udp(40000, 4500, ByteArray(4)))
        assertEquals(Verdict.Forward, f.outbound(udpOut, udpOut.size))
        val udpReply = ip4("198.51.100.1", "10.0.0.2", Proto.UDP, udp(4500, 40000, ByteArray(4)))
        assertEquals(Verdict.Forward, f.inbound(udpReply, udpReply.size))
        val udpNew = ip4("198.51.100.1", "10.0.0.2", Proto.UDP, udp(4500, 40001, ByteArray(4)))
        assertEquals(Verdict.Drop, f.inbound(udpNew, udpNew.size))

        val ping = ip4("198.51.100.1", "10.0.0.2", Proto.ICMP, TestPackets.icmpEcho(request = true))
        assertEquals(Verdict.Drop, f.inbound(ping, ping.size))
    }

    @Test
    fun `blocking by default passes only allowed traffic, lookups to the tun's DNS and this app's own connections`() {
        val ownUid = 10_999
        val policy = FilterPolicy(blockByDefault = true, rules = listOf(rule("web", ALLOW) { copy(appPackage = "com.example.browser") }))
        val f = PacketFilter(CompiledPolicy(policy, DomainSet.EMPTY, ownUid, listOf("10.0.0.1")) { apps[it] }, uids, now = { clock })
        assertTrue(policy.usesPacketFilter)

        val browser = ip4("10.0.0.2", "93.184.216.34", Proto.TCP, tcp(40000, 443, PacketView.TCP_SYN))
        assertEquals(Verdict.Forward, f.outbound(browser, browser.size))

        owner = 10_200 // the game: no rule
        val game = ip4("10.0.0.2", "93.184.216.34", Proto.TCP, tcp(40001, 443, PacketView.TCP_SYN))
        f.outbound(game, game.size).reply() // a reset
        val gameUdp = ip4("10.0.0.2", "93.184.216.34", Proto.UDP, udp(40002, 3478, ByteArray(20)))
        assertEquals(Verdict.Drop, f.outbound(gameUdp, gameUdp.size))

        // Any app may ask the tun's DNS, but no other server.
        val lookup = query("example.com")
        assertEquals(Verdict.Forward, f.outbound(lookup, lookup.size))
        val otherDns = ip4("10.0.0.2", "8.8.8.8", Proto.UDP, udp(40003, 53, dnsQuery(1, "example.com", Dns.TYPE_A)))
        assertEquals(Verdict.Drop, f.outbound(otherDns, otherDns.size))

        owner = ownUid // health checks, DoH
        val own = ip4("10.0.0.2", "1.1.1.1", Proto.TCP, tcp(40004, 443, PacketView.TCP_SYN))
        assertEquals(Verdict.Forward, f.outbound(own, own.size))

        val ping = ip4("10.0.0.2", "93.184.216.34", Proto.ICMP, TestPackets.icmpEcho(request = true))
        assertEquals(Verdict.Drop, f.outbound(ping, ping.size))

        // New connections from outside are dropped; replies still arrive.
        val synIn = ip4("198.51.100.1", "10.0.0.2", Proto.TCP, tcp(5555, 22, PacketView.TCP_SYN))
        assertEquals(Verdict.Drop, f.inbound(synIn, synIn.size))
        val synAck = ip4("93.184.216.34", "10.0.0.2", Proto.TCP, tcp(443, 40000, PacketView.TCP_SYN or PacketView.TCP_ACK))
        assertEquals(Verdict.Forward, f.inbound(synAck, synAck.size))
        val dnsReply = ip4("10.0.0.1", "10.0.0.2", Proto.UDP, udp(53, 40000, dnsResponse(0x1234, "example.com", "203.0.113.7")))
        assertEquals(Verdict.Forward, f.inbound(dnsReply, dnsReply.size))
    }

    @Test
    fun `turning on blocking by default applies to running flows`() {
        val f = filter(FilterPolicy())
        val any = ip4("10.0.0.2", "93.184.216.34", Proto.UDP, udp(40002, 3478, ByteArray(20)))
        assertEquals(Verdict.Forward, f.outbound(any, any.size))
        f.policy = CompiledPolicy(FilterPolicy(blockByDefault = true), DomainSet.EMPTY, 10_999) { null }
        assertEquals(Verdict.Drop, f.outbound(any, any.size))
    }

    @Test
    fun `the relay check's DNS query gets out and back when everything else is blocked, its ping doesn't`() {
        owner = -1 // Android can't name the owner yet
        val source = FilterPolicy(blockByDefault = true, dohUrl = "https://dns.example.com/dns-query", denylist = listOf("ads.example.com"), blockDoh = true)
        val f = PacketFilter(CompiledPolicy(source, DomainSet.EMPTY, 10_999, listOf("10.0.0.1")) { null }, uids, now = { clock })

        val query = ip4("10.0.0.2", "10.0.0.1", Proto.UDP, udp(40000, 53, ROOT_QUERY))
        assertEquals(Verdict.Forward, f.outbound(query, query.size)) // to the engine, not answered here
        val answer = ip4("10.0.0.1", "10.0.0.2", Proto.UDP, udp(53, 40000, ROOT_QUERY))
        assertEquals(Verdict.Forward, f.inbound(answer, answer.size))

        val ping = ip4("10.0.0.2", "10.0.0.1", Proto.ICMP, TestPackets.icmpEcho(request = true))
        assertEquals(Verdict.Drop, f.outbound(ping, ping.size))
    }

    @Test
    fun `a new policy judges existing flows again`() {
        val f = filter(FilterPolicy(rules = listOf(rule("x", ALLOW))))
        val packet = ip4("10.0.0.2", "192.0.2.1", Proto.TCP, tcp(40000, 80, PacketView.TCP_ACK))
        assertEquals(Verdict.Forward, f.outbound(packet, packet.size))
        f.policy = CompiledPolicy(FilterPolicy(rules = listOf(rule("y", BLOCK) { copy(destination = "192.0.2.0/24") })), DomainSet.EMPTY) { null }
        val reset = f.outbound(packet, packet.size).reply()
        assertEquals(PacketView.TCP_RST, reset.tcpFlags) // the segment had ACK: RST with its ack as seq
    }

    @Test
    fun `garbage is forwarded untouched`() {
        val f = filter(FilterPolicy(denylist = listOf("ads.example.com"), rules = listOf(rule("all", BLOCK) { copy(protocol = FirewallRule.L4.TCP) })))
        val junk = byteArrayOf(0x45, 0, 0)
        assertEquals(Verdict.Forward, f.outbound(junk, junk.size))
        val notDns = ip4("10.0.0.2", "10.0.0.1", Proto.UDP, udp(40000, 53, byteArrayOf(1, 2, 3)))
        assertEquals(Verdict.Forward, f.outbound(notDns, notDns.size))
    }

    @Test
    fun `a blocked inbound packet does not block the app's own packets to that peer`() {
        val policy = FilterPolicy(blockByDefault = true, rules = listOf(rule("calls", ALLOW) { copy(appPackage = "com.example.browser") }))
        val f = PacketFilter(CompiledPolicy(policy, DomainSet.EMPTY, 10_999, listOf("10.0.0.1")) { apps[it] }, uids, now = { clock })

        val early = ip4("93.184.216.34", "10.0.0.2", Proto.UDP, udp(3478, 40000, ByteArray(20)))
        assertEquals(Verdict.Drop, f.inbound(early, early.size))
        val own = ip4("10.0.0.2", "93.184.216.34", Proto.UDP, udp(40000, 3478, ByteArray(20)))
        assertEquals(Verdict.Forward, f.outbound(own, own.size))
        assertEquals(Verdict.Forward, f.inbound(early, early.size)) // now a reply
    }
}
