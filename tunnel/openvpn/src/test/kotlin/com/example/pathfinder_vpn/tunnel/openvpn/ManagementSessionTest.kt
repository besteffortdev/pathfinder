package com.example.pathfinder_vpn.tunnel.openvpn

import com.example.pathfinder_vpn.tunnel.api.TunConfig
import com.example.pathfinder_vpn.tunnel.openvpn.ManagementSession.Event
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ManagementSessionTest {
    private class FakeHost : ManagementHost {
        val sent = mutableListOf<String>()
        val tuns = mutableListOf<TunConfig>()
        var protects = 0
        var allowTun = true
        var signed: Pair<ByteArray, String>? = null

        override fun send(command: String) {
            sent += command
        }

        override fun sendWithTun(command: String, config: TunConfig): Boolean {
            if (!allowTun) return false
            tuns += config
            sent += "$command [fd]"
            return true
        }

        override fun protectReceived(): Boolean = true.also { protects++ }

        override fun sign(data: ByteArray, algorithm: String): ByteArray {
            signed = data to algorithm
            return byteArrayOf(9, 9)
        }
    }

    private val host = FakeHost()

    private fun session(credentials: Credentials? = Credentials("jdoe", "p\"w"), keyPassword: String? = null, pem: String? = null) =
        ManagementSession("Corp", credentials, keyPassword, pem, host)

    private fun ManagementSession.feed(vararg lines: String): List<Event> = lines.mapNotNull(::onLine)

    private fun ManagementSession.negotiate(): List<Event> = feed(
        ">INFO:OpenVPN Management Interface Version 5 -- type 'help' for more info",
        ">HOLD:Waiting for hold release:0",
        "SUCCESS: hold release succeeded",
        ">NEED-OK:Need 'PROTECTFD' confirmation MSG:protect_fd_nonlocal",
        ">PASSWORD:Need 'Auth' username/password",
        ">STATE:1700000000,AUTH,,,,,,",
        ">NEED-OK:Need 'IFCONFIG' confirmation MSG:10.8.0.6 255.255.255.0 1500 subnet",
        ">NEED-OK:Need 'IFCONFIG6' confirmation MSG:fd00::1000/64",
        // As OpenVPN on Android sends them: every route says "dev android-gw".
        ">NEED-OK:Need 'ROUTE' confirmation MSG:0.0.0.0 128.0.0.0 10.8.0.1 dev android-gw",
        ">NEED-OK:Need 'ROUTE' confirmation MSG:128.0.0.0 128.0.0.0 10.8.0.1 dev android-gw",
        ">NEED-OK:Need 'ROUTE' confirmation MSG:192.168.1.0 255.255.255.0 127.100.103.119 dev android-gw",
        ">NEED-OK:Need 'ROUTE6' confirmation MSG:::/0 vpnservice-tun",
        ">NEED-OK:Need 'DNSSERVER' confirmation MSG:10.8.0.1",
        ">NEED-OK:Need 'DNSDOMAIN' confirmation MSG:corp.example.com",
        ">NEED-OK:Need 'PERSIST_TUN_ACTION' confirmation MSG:",
        ">NEED-OK:Need 'OPENTUN' confirmation MSG:tun",
        ">STATE:1700000001,CONNECTED,SUCCESS,10.8.0.6,192.0.2.1,1194,,",
    )

    private val expectedTun = TunConfig(
        sessionName = "Corp",
        addresses = listOf("10.8.0.6/24", "fd00::1000/64"),
        routes = listOf("10.8.0.0/24", "0.0.0.0/1", "128.0.0.0/1", "::/0"),
        dnsServers = listOf("10.8.0.1"),
        searchDomains = listOf("corp.example.com"),
        mtu = 1500,
        excludedRoutes = listOf("192.168.1.0/24"),
    )

    @Test
    fun `answers the Android requests and reports the negotiated tun`() {
        val s = session()
        val events = s.negotiate()

        assertEquals(listOf(Event.Connected(expectedTun)), events)
        assertEquals(listOf(expectedTun), host.tuns)
        assertEquals(1, host.protects)
        assertEquals(
            listOf(
                "version 3", "bytecount 5", "state on", "log on", "hold release",
                "needok 'PROTECTFD' ok",
                "username \"Auth\" \"jdoe\"", "password \"Auth\" \"p\\\"w\"",
                "needok 'IFCONFIG' ok", "needok 'IFCONFIG6' ok",
                "needok 'ROUTE' ok", "needok 'ROUTE' ok", "needok 'ROUTE' ok", "needok 'ROUTE6' ok",
                "needok 'DNSSERVER' ok", "needok 'DNSDOMAIN' ok",
                "needok 'PERSIST_TUN_ACTION' OPEN_BEFORE_CLOSE",
                "needok 'OPENTUN' ok [fd]",
            ),
            host.sent,
        )
    }

    @Test
    fun `a reconnect with the same settings keeps the tun`() {
        val s = session()
        s.negotiate()
        host.sent.clear()

        val events = s.feed(
            ">STATE:1700000100,RECONNECTING,ping-restart,,,,,",
            ">NEED-OK:Need 'IFCONFIG' confirmation MSG:10.8.0.6 255.255.255.0 1500 subnet",
            ">NEED-OK:Need 'IFCONFIG6' confirmation MSG:fd00::1000/64",
            ">NEED-OK:Need 'ROUTE' confirmation MSG:0.0.0.0 128.0.0.0 10.8.0.1 dev android-gw",
            ">NEED-OK:Need 'ROUTE' confirmation MSG:128.0.0.0 128.0.0.0 10.8.0.1 dev android-gw",
            ">NEED-OK:Need 'ROUTE' confirmation MSG:192.168.1.0 255.255.255.0 127.100.103.119 dev android-gw",
            ">NEED-OK:Need 'ROUTE6' confirmation MSG:::/0 vpnservice-tun",
            ">NEED-OK:Need 'DNSSERVER' confirmation MSG:10.8.0.1",
            ">NEED-OK:Need 'DNSDOMAIN' confirmation MSG:corp.example.com",
            ">NEED-OK:Need 'PERSIST_TUN_ACTION' confirmation MSG:",
            ">STATE:1700000101,CONNECTED,SUCCESS,10.8.0.6,192.0.2.1,1194,,",
            ">BYTECOUNT:2048,1024",
        )

        assertEquals(listOf(Event.Reconnecting("ping-restart"), Event.Connected(expectedTun), Event.Bytes(2048, 1024)), events)
        assertEquals("needok 'PERSIST_TUN_ACTION' NOACTION", host.sent.last())
        assertEquals(1, host.tuns.size)
    }

    @Test
    fun `a pushed default route goes through the tunnel`() {
        val s = session()
        s.feed(
            ">NEED-OK:Need 'IFCONFIG' confirmation MSG:192.168.101.2 255.255.255.0 1500 subnet",
            ">NEED-OK:Need 'ROUTE' confirmation MSG:0.0.0.0 0.0.0.0 192.168.101.1 dev android-gw",
            ">NEED-OK:Need 'OPENTUN' confirmation MSG:tun",
        )
        assertEquals(listOf("192.168.101.0/24", "0.0.0.0/0"), host.tuns[0].routes)
        assertEquals(emptyList<String>(), host.tuns[0].excludedRoutes)
    }

    @Test
    fun `net30 and p2p topologies`() {
        val s = session()
        s.feed(
            ">NEED-OK:Need 'IFCONFIG' confirmation MSG:10.8.0.6 10.8.0.5 1500 net30",
            ">NEED-OK:Need 'OPENTUN' confirmation MSG:tun",
        )
        assertEquals(listOf("10.8.0.6/30"), host.tuns[0].addresses)
        assertEquals(listOf("10.8.0.4/30"), host.tuns[0].routes)

        val p2p = session()
        p2p.feed(
            ">NEED-OK:Need 'IFCONFIG' confirmation MSG:10.8.0.6 10.8.0.5 1400 p2p",
            ">NEED-OK:Need 'OPENTUN' confirmation MSG:tun",
        )
        assertEquals(listOf("10.8.0.6/32"), host.tuns[1].addresses)
        assertEquals(listOf("10.8.0.5/32"), host.tuns[1].routes)
        assertEquals(1400, host.tuns[1].mtu)
    }

    @Test
    fun `failures the user can act on`() {
        assertEquals(listOf(Event.Failed("Enter the username and password for Corp first")), session(credentials = null).feed(">PASSWORD:Need 'Auth' username/password"))
        assertEquals(listOf(Event.Failed("The server rejected the username or password")), session().feed(">PASSWORD:Verification Failed: 'Auth'"))
        assertEquals(
            listOf(Event.Failed("The server asks for a one-time code, which this version does not support yet")),
            session().feed(">PASSWORD:Need 'Auth' username/password SC:1,Enter your PIN"),
        )
        assertEquals(
            listOf(Event.Failed("The private key is encrypted and the profile has no passphrase")),
            session().feed(">PASSWORD:Need 'Private Key' password"),
        )
        assertEquals(listOf(Event.Failed("The server rejected the username or password")), session().feed(">STATE:1,EXITING,auth-failure,,"))
        val logged = session()
        assertEquals(
            listOf(Event.Failed("TLS Error: TLS key negotiation failed to occur within 60 seconds")),
            logged.feed(">LOG:1,I,Attempting to establish TCP connection", ">LOG:2,N,TLS Error: TLS key negotiation failed to occur within 60 seconds", ">STATE:3,EXITING,SIGTERM,,"),
        )
        host.allowTun = false
        assertEquals(listOf(Event.Failed("Android did not allow the VPN interface")), session().feed(">NEED-OK:Need 'OPENTUN' confirmation MSG:tun"))
        assertEquals("needok 'OPENTUN' cancel", host.sent.last())
    }

    @Test
    fun `KeyChain certificate and signatures`() {
        val s = session(pem = "-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n")
        s.feed(">NEED-CERTIFICATE:macosx-keychain:subject:o=OpenVPN-TEST", ">PK_SIGN:AQID,RSA_PKCS1_PSS_PADDING,hashalg=SHA256,saltlen=digest")
        assertEquals("certificate\n-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\nEND", host.sent[0])
        assertEquals(listOf<Byte>(1, 2, 3), host.signed!!.first.toList())
        assertEquals("RSA_PKCS1_PSS_PADDING,hashalg=SHA256,saltlen=digest", host.signed!!.second)
        assertEquals("pk-sig\nCQk=\nEND", host.sent[1])
        assertEquals(listOf(Event.Failed("The server asked for a client certificate, but the profile has none")), session().feed(">NEED-CERTIFICATE:x"))
    }
}
