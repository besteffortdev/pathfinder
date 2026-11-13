package com.example.pathfinder_vpn.config.format

import com.example.pathfinder_vpn.core.model.DnsFilterSettings
import com.example.pathfinder_vpn.core.model.Domains
import com.example.pathfinder_vpn.core.model.FirewallRule
import com.example.pathfinder_vpn.core.model.IpBytes
import com.example.pathfinder_vpn.core.model.ProfileSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Valid rules plus one message per rule that was left out. */
data class ParsedRules(val rules: List<FirewallRule>, val errors: List<String>)

/** Firewall rules and DNS filter blocks, shared by provisioning files and managed configurations. */
object FilterParsing {
    private val json = Json { ignoreUnknownKeys = false }

    /** The managed firewall_rules key: a JSON array in the provisioning file's rule format. */
    fun parseRules(text: String, source: ProfileSource): ParsedRules {
        val array = try {
            json.parseToJsonElement(text) as? JsonArray
        } catch (_: IllegalArgumentException) {
            null
        } ?: return ParsedRules(emptyList(), listOf("firewall_rules must be a JSON array of rules"))
        return rules(array, source)
    }

    internal fun rules(elements: List<JsonElement>, source: ProfileSource): ParsedRules {
        val rules = mutableListOf<FirewallRule>()
        val errors = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        elements.forEachIndexed { index, element ->
            val id = ((element as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content
            try {
                val dto = decodeOrFail(FirewallRuleDto.serializer(), element)
                if (!ID.matches(dto.id)) fail("'id' may only use letters, digits, '.', '_' and '-' (at most 64)")
                if (!seen.add(dto.id)) fail("an earlier rule has the same id")
                if (dto.priority !in 0..10_000) fail("'priority' must be from 0 to 10000")
                val rule = FirewallRule(
                    id = dto.id,
                    enabled = dto.enabled,
                    action = FirewallRule.Action.valueOf(dto.action.name),
                    direction = FirewallRule.Direction.valueOf(dto.direction.name),
                    appPackage = dto.appPackage?.trim(),
                    protocol = FirewallRule.L4.valueOf(dto.protocol.name),
                    destination = dto.destination?.trim(),
                    ports = dto.ports?.trim(),
                    priority = dto.priority,
                    source = source,
                )
                rule.problem()?.let(::fail)
                rules += rule
            } catch (e: ProvisioningException) {
                errors += "${if (id != null) "Firewall rule '$id'" else "firewallRules[$index]"}: ${e.message}"
            }
        }
        return ParsedRules(rules, errors)
    }

    internal fun dnsFilter(element: JsonElement): DnsFilterSettings {
        val dto = try {
            json.decodeFromJsonElement(DnsFilterDto.serializer(), element)
        } catch (e: IllegalArgumentException) {
            fail("dnsFilter: ${describeDecoding(e)}")
        }
        dto.upstream.forEach {
            val value = it.trim()
            if (!isHttpsUrl(value) && IpBytes.parse(value) == null) fail("dnsFilter.upstream: '$it' is neither an IP address nor an https:// URL")
        }
        dto.blocklistUrls.forEach { if (!isHttpsUrl(it.trim())) fail("dnsFilter.blocklistUrls: '$it' is not an https:// URL") }
        (dto.allowlist + dto.denylist).forEach { if (!Domains.isName(it.removePrefix("*."))) fail("dnsFilter: '$it' is not a domain name") }
        val mode = if (dto.mode == DnsModeDto.LOCAL) DnsFilterSettings.Mode.LOCAL_BLOCKLIST else DnsFilterSettings.Mode.UPSTREAM_FILTERING_DNS
        if (dto.enabled && mode == DnsFilterSettings.Mode.UPSTREAM_FILTERING_DNS && dto.upstream.isEmpty()) {
            fail("dnsFilter.upstream is required in upstream_filtering_dns mode")
        }
        if (dto.enabled && mode == DnsFilterSettings.Mode.LOCAL_BLOCKLIST && dto.blocklistUrls.isEmpty()) {
            fail("dnsFilter.blocklistUrls is required in local_blocklist mode")
        }
        return DnsFilterSettings(
            enabled = dto.enabled,
            mode = mode,
            upstream = dto.upstream.map(String::trim),
            blocklistUrls = dto.blocklistUrls.map(String::trim),
            allowlist = dto.allowlist.map { Domains.normalize(it.removePrefix("*.")) },
            denylist = dto.denylist.map { Domains.normalize(it.removePrefix("*.")) },
            blockDoh = dto.blockDoh,
        )
    }

    fun isHttpsUrl(text: String): Boolean =
        text.startsWith("https://") && text.length > 8 && text.none { it.isWhitespace() } &&
            runCatching { java.net.URI(text).host }.getOrNull()?.isNotEmpty() == true

    private fun <T> decodeOrFail(serializer: kotlinx.serialization.KSerializer<T>, element: JsonElement): T = try {
        json.decodeFromJsonElement(serializer, element)
    } catch (e: IllegalArgumentException) {
        fail(describeDecoding(e))
    }
}
