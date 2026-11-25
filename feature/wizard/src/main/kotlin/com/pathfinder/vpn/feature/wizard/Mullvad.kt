package com.pathfinder.vpn.feature.wizard

import com.pathfinder.vpn.core.designsystem.appString
import java.io.IOException
import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Mullvad refused the request; [message] is its answer. */
class MullvadRefused(message: String) : Exception(message)

/**
 * The two calls of Mullvad's own mullvad-wg.sh: the public WireGuard relay list, and `POST /wg`,
 * which registers a public key as one of the account's devices (again for a key it already has)
 * and answers with its tunnel addresses, "10.x.y.z/32,fc00:…/128".
 */
object Mullvad {
    private const val RELAYS_URL = "https://api.mullvad.net/public/relays/wireguard/v1/"
    private const val REGISTER_URL = "https://api.mullvad.net/wg"

    /** What mullvad-wg.sh writes: Mullvad's resolver inside the tunnel, port 51820. */
    const val DNS = "10.64.0.1"
    const val PORT = 51820

    private val json = Json { ignoreUnknownKeys = true }

    /** The 16 digits of an account number typed with or without spaces; null when it isn't one. */
    fun accountNumber(text: String): String? =
        text.filterNot { it.isWhitespace() || it == '-' }.takeIf { it.length == 16 && it.all(Char::isDigit) }

    fun parseRelays(text: String): List<ServerCountry> {
        val root = json.parseToJsonElement(text).jsonObject
        return root.array("countries").map { country ->
            country as JsonObject
            ServerCountry(
                code = country.string("code"),
                name = country.string("name"),
                cities = country.array("cities").map { city ->
                    city as JsonObject
                    ServerCity(
                        code = city.string("code"),
                        name = city.string("name"),
                        relays = city.array("relays").map { relay ->
                            relay as JsonObject
                            ServerRelay(relay.string("hostname"), relay.string("ipv4_addr_in"), relay.string("public_key"))
                        },
                    )
                }.filter { it.relays.isNotEmpty() },
            )
        }.filter { it.cities.isNotEmpty() }
    }

    /** The addresses in a `/wg` answer; anything else is Mullvad's error text (mullvad-wg.sh's check). */
    fun parseAddresses(body: String): List<String> {
        val text = body.trim()
        val addresses = text.split(',').map { it.trim() }
        if (!ADDRESSES.matches(text) || addresses.any { '/' !in it }) {
            throw MullvadRefused(text.take(300).ifEmpty { appString(R.string.wizard_mullvad_empty_answer) })
        }
        return addresses
    }

    /** The .conf mullvad-wg.sh would write for [relay]; the wizard parses it like any other. */
    fun conf(relay: ServerRelay, privateKey: String, addresses: List<String>): String = buildString {
        appendLine("[Interface]")
        appendLine("PrivateKey = $privateKey")
        appendLine("Address = ${addresses.joinToString(", ")}")
        appendLine("DNS = $DNS")
        appendLine("[Peer]")
        appendLine("PublicKey = ${relay.publicKey}")
        appendLine("Endpoint = ${relay.ipv4}:$PORT")
        appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
    }

    /** Blocking: call on an IO thread. */
    fun fetchRelays(): List<ServerCountry> {
        val (status, body) = Http.request(RELAYS_URL)
        if (status !in 200..299) throw IOException("HTTP $status")
        return parseRelays(body)
    }

    /** Blocking: registers [publicKey] with the account and returns the tunnel addresses. */
    fun register(account: String, publicKey: String): List<String> {
        val form = "account=${URLEncoder.encode(account, "UTF-8")}&pubkey=${URLEncoder.encode(publicKey, "UTF-8")}"
        // An error status keeps its body: Mullvad's reason.
        val (_, body) = Http.request(REGISTER_URL, method = "POST", body = form, contentType = "application/x-www-form-urlencoded")
        return parseAddresses(body)
    }

    private val ADDRESSES = Regex("^[0-9a-f:/.,]+$")

    private fun JsonObject.array(key: String): JsonArray = get(key)?.jsonArray ?: JsonArray(emptyList())
    private fun JsonObject.string(key: String): String = get(key)?.jsonPrimitive?.content ?: throw IOException("relay list without $key")
}
