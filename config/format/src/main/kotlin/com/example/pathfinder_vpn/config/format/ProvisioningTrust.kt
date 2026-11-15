package com.example.pathfinder_vpn.config.format

import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.DnsFilterSettings
import com.example.pathfinder_vpn.core.model.label
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Detached signatures for files in the provisioning folder: any app can create files in
 * Documents/ without a permission, so a folder file is only trusted when the organization's key
 * signed it. `office.vpnconf.json` is signed by `office.vpnconf.json.sig`, made with
 * `openssl dgst -sha256 -sign key.pem -out office.vpnconf.json.sig office.vpnconf.json`.
 */
object ProvisioningSignature {
    const val SUFFIX = ".sig"

    /** The key in a PEM "PUBLIC KEY" block (EC, RSA or Ed25519), or null when it is not one. */
    fun publicKey(pem: String): PublicKey? {
        val body = pem.lineSequence().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("-----") }.joinToString("")
        val der = runCatching { Base64.getDecoder().decode(body) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        return listOf("EC", "RSA", "Ed25519").firstNotNullOfOrNull { algorithm ->
            runCatching { KeyFactory.getInstance(algorithm).generatePublic(X509EncodedKeySpec(der)) }.getOrNull()
        }
    }

    /** True when [signature] (binary, as openssl writes it, or the same in Base64) signs exactly [file]. */
    fun verify(file: ByteArray, signature: ByteArray, key: PublicKey): Boolean {
        val algorithm = when (key.algorithm) {
            "EC" -> "SHA256withECDSA"
            "RSA" -> "SHA256withRSA"
            else -> "Ed25519"
        }
        val decoded = runCatching { Base64.getMimeDecoder().decode(signature) }.getOrNull()
        return listOfNotNull(signature, decoded).any { candidate ->
            runCatching {
                Signature.getInstance(algorithm).run {
                    initVerify(key)
                    update(file)
                    verify(candidate)
                }
            }.getOrDefault(false)
        }
    }
}

/** What applying a provisioning file would change, in lines for the user who approves it. */
object ProvisioningSummary {
    fun describe(parsed: ParsedProvisioning): List<String> = buildList {
        if (parsed.profiles.isNotEmpty()) {
            val names = parsed.profiles.joinToString(", ") { "${it.profile.name} (${it.profile.protocol.label()})" }
            add("Adds or updates ${count(parsed.profiles.size, "profile")}: $names")
        }
        if (parsed.groups.isNotEmpty()) {
            add("Adds or updates ${count(parsed.groups.size, "failover group")}: ${parsed.groups.joinToString(", ") { it.name }}")
        }
        if (parsed.mode == ImportMode.REPLACE) add("Removes profiles and groups from earlier files that this one doesn't list")
        if (parsed.duplicateNames.isNotEmpty()) {
            add("Leaves out later profiles or groups with a name used earlier in the file: ${parsed.duplicateNames.joinToString(", ")}")
        }
        parsed.defaultTargetRef?.let { ref ->
            val name = when (val target = parsed.defaultTarget) {
                is ConnectTarget.Single -> parsed.profiles.first { it.profile.id == target.profileId }.profile.name
                is ConnectTarget.Group -> parsed.groups.first { it.id == target.groupId }.name
                null -> ref.removePrefix("profile:").removePrefix("group:")
            }
            add("Makes $name the default connection")
        }
        parsed.killSwitch?.let { add("Turns the kill switch ${if (it) "on" else "off"}") }
        parsed.dnsFilter?.let { add(dnsFilter(it)) }
        parsed.firewallRules?.let { add("Replaces the firewall rules from files with ${count(it.size, "rule")}") }
        parsed.firewallBlockByDefault?.let { add(if (it) "Makes the firewall block everything no rule allows" else "Makes the firewall allow everything no rule blocks") }
    }

    private fun dnsFilter(f: DnsFilterSettings): String = when {
        !f.enabled -> "Turns ad blocking off"
        f.mode == DnsFilterSettings.Mode.UPSTREAM_FILTERING_DNS ->
            "Sends all DNS lookups to ${f.upstream.joinToString(", ").ifEmpty { "the profile's DNS" }}"
        else -> "Turns on ad blocking with ${count(f.blocklistUrls.size, "blocklist")}"
    }

    private fun count(n: Int, what: String) = if (n == 1) "1 $what" else "$n ${what}s"
}
