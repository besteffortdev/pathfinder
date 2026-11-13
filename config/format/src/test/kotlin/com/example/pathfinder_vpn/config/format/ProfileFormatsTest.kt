package com.example.pathfinder_vpn.config.format

import com.example.pathfinder_vpn.config.parsers.OvpnParser
import com.example.pathfinder_vpn.config.parsers.SswanParser
import com.example.pathfinder_vpn.config.parsers.SswanProfile
import com.example.pathfinder_vpn.config.parsers.WireGuardConfParser
import com.example.pathfinder_vpn.core.model.CertRef
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2.Auth
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.model.SplitTunnel
import java.time.Instant
import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProfileFormatsTest {
    private val secrets = mutableMapOf<SecretRef, String>()
    private fun secret(value: String) = SecretRef("ref${secrets.size}").also { secrets[it] = value }
    private fun key(fill: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { fill.toByte() })

    private fun profile(protocol: Protocol, settings: ProtocolSettings, network: NetworkOptions = NetworkOptions(), locked: Boolean = false) =
        Profile("id1", "Home office", protocol, ProfileSource.USER, locked, network, settings, Instant.EPOCH)

    private val wireGuard = profile(
        Protocol.WIREGUARD,
        ProtocolSettings.WireGuard(
            privateKeyRef = secret(key(1)),
            addresses = listOf("10.0.0.2/32", "fd00::2/128"),
            peers = listOf(
                ProtocolSettings.WireGuard.Peer(key(2), secret(key(3)), "vpn.example.com:51820", listOf("0.0.0.0/0", "::/0"), 25),
            ),
        ),
        NetworkOptions(dnsServers = listOf("10.0.0.1"), searchDomains = listOf("corp.example"), mtu = 1380,
            splitTunnel = SplitTunnel(SplitTunnel.AppMode.EXCLUDE, listOf("com.example.bank"))),
    )

    @Test
    fun `a WireGuard profile reads back from its conf file`() {
        val export = ProfileFormats.write(wireGuard, ProfileFormat.WIREGUARD_CONF, credentials = false) { secrets[it] }
        val conf = WireGuardConfParser.parse(export.text).getOrThrow()

        assertEquals("Home-office.conf", export.fileName)
        assertEquals(key(1), conf.privateKey)
        assertEquals(listOf("10.0.0.2/32", "fd00::2/128"), conf.addresses)
        assertEquals(listOf("10.0.0.1"), conf.dnsServers)
        assertEquals(listOf("corp.example"), conf.searchDomains)
        assertEquals(1380, conf.mtu)
        val peer = conf.peers.single()
        assertEquals(key(3), peer.presharedKey)
        assertEquals("vpn.example.com:51820", peer.endpoint)
        assertEquals(25, peer.persistentKeepalive)
        assertTrue("ExcludedApplications = com.example.bank" in export.text)
    }

    private val openVpn = OvpnParser.parse(
        """
        client
        dev tun
        remote vpn.example.com 1194 udp
        remote-cert-tls server
        auth-user-pass
        <ca>
        -----BEGIN CERTIFICATE-----
        MIIB
        -----END CERTIFICATE-----
        </ca>
        <tls-crypt>
        -----BEGIN OpenVPN Static key V1-----
        abcd
        -----END OpenVPN Static key V1-----
        </tls-crypt>
        """.trimIndent(),
    ).getOrThrow().let {
        profile(
            Protocol.OPENVPN,
            ProtocolSettings.OpenVpn(it.config, secret("alice"), secret("s3cret"), keyMaterialRef = secret(it.keyMaterial!!)),
        )
    }

    @Test
    fun `an OpenVPN profile gets its keys back, and its credentials only when asked`() {
        val without = ProfileFormats.write(openVpn, ProfileFormat.OVPN, credentials = false) { secrets[it] }
        val parsed = OvpnParser.parse(without.text).getOrThrow()
        assertTrue("<tls-crypt>" in without.text)
        assertNull(parsed.username)
        assertTrue(parsed.needsCredentials)
        assertTrue(without.notes.any { "asked when connecting" in it })

        val with = OvpnParser.parse(ProfileFormats.write(openVpn, ProfileFormat.OVPN, credentials = true) { secrets[it] }.text).getOrThrow()
        assertEquals("alice", with.username)
        assertEquals("s3cret", with.password)
    }

    private val ca = "-----BEGIN CERTIFICATE-----\n" + Base64.getEncoder().encodeToString(ByteArray(40) { 7 }) + "\n-----END CERTIFICATE-----"

    private val ikev2 = profile(
        Protocol.IKEV2,
        ProtocolSettings.Ikev2(
            server = "vpn.example.com",
            remoteId = "vpn.example.com",
            serverCa = ProtocolSettings.Ikev2.ServerCa.Pem(ca),
            auth = Auth.EapMschapv2("bob", secret("pw-bob")),
        ),
        NetworkOptions(splitTunnel = SplitTunnel(excludedRoutes = listOf("192.168.0.0/16"))),
    )

    @Test
    fun `an IKEv2 profile reads back from its sswan file`() {
        val export = ProfileFormats.write(ikev2, ProfileFormat.SSWAN, credentials = true) { secrets[it] }
        val sswan = SswanParser.parse(export.text).getOrThrow()

        assertEquals(SswanProfile.Type.EAP, sswan.type)
        assertEquals("vpn.example.com", sswan.server)
        assertEquals("bob", sswan.username)
        assertEquals("pw-bob", sswan.password)
        assertEquals(listOf("192.168.0.0/16"), sswan.excludedRoutes)
        assertEquals(ca.lines().drop(1).first(), sswan.caPem!!.lines().drop(1).joinToString("").substringBefore("-----"))

        val anonymous = SswanParser.parse(ProfileFormats.write(ikev2, ProfileFormat.SSWAN, credentials = false) { secrets[it] }.text).getOrThrow()
        assertNull(anonymous.username)
    }

    @Test
    fun `formats follow the protocol, and locked or PSK profiles are limited`() {
        assertEquals(listOf(ProfileFormat.WIREGUARD_QR, ProfileFormat.WIREGUARD_CONF, ProfileFormat.VPNCONF), ProfileFormats.available(wireGuard))
        assertEquals(emptyList<ProfileFormat>(), ProfileFormats.available(wireGuard.copy(locked = true)))
        val psk = ikev2.copy(settings = (ikev2.settings as ProtocolSettings.Ikev2).copy(auth = Auth.Psk(secret("psk"))))
        assertEquals(listOf(ProfileFormat.VPNCONF), ProfileFormats.available(psk))
        val cert = ikev2.copy(settings = (ikev2.settings as ProtocolSettings.Ikev2).copy(auth = Auth.Certificate(CertRef("me"))))
        assertFalse(ProfileFormats.hasOptionalCredentials(cert, ProfileFormat.SSWAN))
        assertTrue(ProfileFormats.write(cert, ProfileFormat.SSWAN, credentials = true) { secrets[it] }.notes.any { "credential store" in it })
    }

    @Test
    fun `a Pathfinder file holds just this profile`() {
        val export = ProfileFormats.write(openVpn, ProfileFormat.VPNCONF, credentials = false) { secrets[it] }
        val parsed = ProvisioningParser.parse(export.text, ProfileSource.FILE_IMPORT, Instant.EPOCH).getOrThrow()
        assertEquals(listOf("Home office"), parsed.profiles.map { it.profile.name })
        assertEquals("Home-office.vpnconf.json", export.fileName)
    }
}
