package com.example.pathfinder_vpn.config.parsers

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * A strongSwan Android client profile (`.sswan`, docs.strongswan.org "Android VPN client
 * profiles"), checked for what our IKEv2 engine supports. The server is always authenticated
 * by certificate; [type] says how this device authenticates.
 */
data class SswanProfile(
    val name: String,
    val type: Type,
    val server: String,
    val port: Int,
    val remoteId: String?,
    val localId: String?,
    /** `remote.cert` as PEM: the CA (or server) certificate to trust; null = the system CAs. */
    val caPem: String?,
    /** EAP identity and password, when the profile has them. */
    val username: String?,
    val password: String?,
    /** `local.p12`: client certificate and key, to install into the Android credential store. */
    val pkcs12: ByteArray?,
    val ikeProposal: String?,
    val espProposal: String?,
    val dnsServers: List<String>,
    val mtu: Int?,
    val includedRoutes: List<String>,
    val excludedRoutes: List<String>,
    /** Only these apps use the VPN (`apps`), or these apps bypass it (`excluded-apps`). */
    val apps: List<String>,
    val excludedApps: List<String>,
    val warnings: List<String>,
) {
    enum class Type(val key: String, val certificate: Boolean, val eap: Boolean) {
        EAP("ikev2-eap", certificate = false, eap = true),
        CERTIFICATE("ikev2-cert", certificate = true, eap = false),
        CERTIFICATE_EAP("ikev2-cert-eap", certificate = true, eap = true),
        EAP_TLS("ikev2-eap-tls", certificate = true, eap = false),
    }
}

object SswanParser {
    private val json = Json { isLenient = false }

    fun parse(text: String): Result<SswanProfile> = runCatching { parseOrThrow(text) }

    private fun parseOrThrow(text: String): SswanProfile {
        val root = try {
            json.parseToJsonElement(text.removePrefix("﻿")) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: fail("This is not a strongSwan profile (.sswan): it is not a JSON object")
        val warnings = mutableListOf<String>()

        val typeKey = root.string("type") ?: fail("The profile has no \"type\"")
        val type = SswanProfile.Type.entries.firstOrNull { it.key == typeKey }
            ?: if (typeKey == "ikev2-byod-eap") fail("BYOD (EAP-TNC) profiles are not supported")
            else fail("Unknown profile type \"$typeKey\"")
        val remote = root.obj("remote") ?: fail("The profile has no \"remote\" section")
        val server = remote.string("addr")?.trim()?.takeIf { it.isNotEmpty() } ?: fail("The profile has no server (remote.addr)")
        if (server.any { it.isWhitespace() || it == '/' }) fail("The server \"$server\" is not a host name or address")
        val port = remote["port"]?.let { (it as? JsonPrimitive)?.intOrNull ?: fail("remote.port must be a number") } ?: 500
        if (port !in 1..65535) fail("remote.port must be from 1 to 65535")
        val local = root.obj("local")

        val caPem = remote.string("cert")?.let { pem(it) ?: fail("remote.cert is not a base64 certificate") }
        val pkcs12 = local?.string("p12")?.let { decode(it) ?: fail("local.p12 is not base64") }
        if (type.certificate && pkcs12 == null) warnings += "Choose a client certificate already installed on this device"

        if (remote.obj("revocation")?.bool("strict") == true) warnings += "Strict revocation checking is not supported; certificates are still checked when status is available"
        if (local?.bool("rsa-pss") == true) warnings += "RSA-PSS signatures are not supported; PKCS#1 is used"
        if (remote.bool("certreq") == false) warnings += "Certificate requests are always sent"
        if (root.containsKey("proxy")) warnings += "The proxy setting is ignored"
        if (root.containsKey("nat-keepalive")) warnings += "The NAT keepalive interval is ignored"
        if (root.bool("ipv6-transport") == true) warnings += "IPv6 transport is used only for IPv6 server addresses"

        val split = root.obj("split-tunneling")
        val included = routes(split?.get("subnets"), "split-tunneling.subnets", warnings).toMutableList()
        if (split?.bool("block-ipv4") == true) included += "0.0.0.0/0"
        if (split?.bool("block-ipv6") == true) included += "::/0"
        val excluded = routes(split?.get("excluded"), "split-tunneling.excluded", warnings)

        val dns = list(root["dns-servers"]).onEach { if (!IpLiterals.isIp(it)) fail("dns-servers: \"$it\" is not an IP address") }
        val mtu = root["mtu"]?.let { (it as? JsonPrimitive)?.intOrNull ?: fail("mtu must be a number") }
        if (mtu != null && mtu !in 1280..1500) fail("mtu must be from 1280 to 1500")
        val apps = list(root["apps"])
        val excludedApps = list(root["excluded-apps"]).takeIf { apps.isEmpty() }.orEmpty()

        return SswanProfile(
            name = root.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: server,
            type = type,
            server = server,
            port = port,
            remoteId = remote.string("id")?.trim()?.takeIf { it.isNotEmpty() },
            localId = local?.string("id")?.trim()?.takeIf { it.isNotEmpty() },
            caPem = caPem,
            username = local?.string("eap_id")?.takeIf { type.eap && it.isNotBlank() },
            password = local?.string("shared_secret")?.takeIf { type.eap && it.isNotEmpty() },
            pkcs12 = pkcs12,
            ikeProposal = root.string("ike-proposal")?.trim()?.takeIf { it.isNotEmpty() },
            espProposal = root.string("esp-proposal")?.trim()?.takeIf { it.isNotEmpty() },
            dnsServers = dns,
            mtu = mtu,
            includedRoutes = included,
            excludedRoutes = excluded,
            apps = apps,
            excludedApps = excludedApps,
            warnings = warnings,
        )
    }

    /** CIDRs and single addresses; strongSwan's `a-b` ranges have no equivalent here. */
    private fun routes(element: JsonElement?, field: String, warnings: MutableList<String>): List<String> =
        list(element).mapNotNull { entry ->
            when {
                IpLiterals.isIp(entry) -> "$entry/${IpLiterals.maxPrefix(entry)}"
                IpLiterals.isCidr(entry) -> entry
                '-' in entry -> null.also { warnings += "$field: the range $entry is not supported and was left out" }
                else -> fail("$field: \"$entry\" is not an address or subnet")
            }
        }

    /** An array of strings, or one space-separated string. */
    private fun list(element: JsonElement?): List<String> = when (element) {
        null -> emptyList()
        is JsonArray -> element.map { ((it as? JsonPrimitive)?.contentOrNull ?: fail("expected a list of strings")).trim() }
        is JsonPrimitive -> element.contentOrNull.orEmpty().split(' ', '\t', '\n', ',')
        else -> fail("expected a list of strings")
    }.filter { it.isNotEmpty() }

    private fun pem(value: String): String? {
        if ("-----BEGIN CERTIFICATE-----" in value) return value.trim()
        val der = decode(value) ?: return null
        return "-----BEGIN CERTIFICATE-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der) +
            "\n-----END CERTIFICATE-----"
    }

    private fun decode(value: String): ByteArray? =
        runCatching { Base64.getMimeDecoder().decode(value.trim()) }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun fail(message: String): Nothing = throw IllegalArgumentException(message)
}
