package com.pathfinder.vpn.feature.wizard

import com.pathfinder.vpn.core.designsystem.appString
import com.pathfinder.vpn.core.model.nameKey
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class MullvadRelay(val hostname: String, val ipv4: String, val publicKey: String)

data class MullvadCity(val code: String, val name: String, val relays: List<MullvadRelay>)

data class MullvadCountry(val code: String, val name: String, val cities: List<MullvadCity>) {
    val relays: List<MullvadRelay> get() = cities.flatMap { it.relays }
}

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
    private const val TIMEOUT_MS = 15_000
    private const val MAX_BYTES = 4 * 1024 * 1024

    /** What mullvad-wg.sh writes: Mullvad's resolver inside the tunnel, port 51820. */
    const val DNS = "10.64.0.1"
    const val PORT = 51820

    /** More would bury Home; a whole country can be imported in a few rounds. */
    const val MAX_IMPORT = 100

    private val json = Json { ignoreUnknownKeys = true }

    /** The 16 digits of an account number typed with or without spaces; null when it isn't one. */
    fun accountNumber(text: String): String? =
        text.filterNot { it.isWhitespace() || it == '-' }.takeIf { it.length == 16 && it.all(Char::isDigit) }

    fun parseRelays(text: String): List<MullvadCountry> {
        val root = json.parseToJsonElement(text).jsonObject
        return root.array("countries").map { country ->
            country as JsonObject
            MullvadCountry(
                code = country.string("code"),
                name = country.string("name"),
                cities = country.array("cities").map { city ->
                    city as JsonObject
                    MullvadCity(
                        code = city.string("code"),
                        name = city.string("name"),
                        relays = city.array("relays").map { relay ->
                            relay as JsonObject
                            MullvadRelay(relay.string("hostname"), relay.string("ipv4_addr_in"), relay.string("public_key"))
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
    fun conf(relay: MullvadRelay, privateKey: String, addresses: List<String>): String = buildString {
        appendLine("[Interface]")
        appendLine("PrivateKey = $privateKey")
        appendLine("Address = ${addresses.joinToString(", ")}")
        appendLine("DNS = $DNS")
        appendLine("[Peer]")
        appendLine("PublicKey = ${relay.publicKey}")
        appendLine("Endpoint = ${relay.ipv4}:$PORT")
        appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
    }

    /** "Gothenburg (se-got-wg-001)", with " 2", " 3"… when taken; the name is added to [taken]. */
    fun profileName(city: MullvadCity, relay: MullvadRelay, taken: MutableSet<String>): String {
        val base = "${city.name} (${relay.hostname})"
        val name = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { nameKey(it) !in taken }
        taken += nameKey(name)
        return name
    }

    /** Blocking: call on an IO thread. */
    fun fetchRelays(): List<MullvadCountry> = parseRelays(request(RELAYS_URL, form = null))

    /** Blocking: registers [publicKey] with the account and returns the tunnel addresses. */
    fun register(account: String, publicKey: String): List<String> {
        val form = "account=${URLEncoder.encode(account, "UTF-8")}&pubkey=${URLEncoder.encode(publicKey, "UTF-8")}"
        return parseAddresses(request(REGISTER_URL, form))
    }

    /** The body of a GET, or of a form POST when [form] is set; an error status keeps its body for [parseAddresses]. */
    private fun request(url: String, form: String?): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            if (form != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                connection.outputStream.use { it.write(form.toByteArray()) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            // InputStream.readNBytes needs API 33.
            val body = stream?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > MAX_BYTES) throw IOException("answer too large")
                }
                out.toString(Charsets.UTF_8.name())
            }.orEmpty()
            if (status !in 200..299 && form == null) throw IOException("HTTP $status")
            return body
        } finally {
            connection.disconnect()
        }
    }

    private val ADDRESSES = Regex("^[0-9a-f:/.,]+$")

    private fun JsonObject.array(key: String): JsonArray = get(key)?.jsonArray ?: JsonArray(emptyList())
    private fun JsonObject.string(key: String): String = get(key)?.jsonPrimitive?.content ?: throw IOException("relay list without $key")
}

/** Selection of a checkbox that stands for several servers. */
enum class Selection { NONE, SOME, ALL }

/** The Mullvad step: account number, the relay tree and which servers are ticked (by host name). */
data class MullvadPicker(
    val account: String = "",
    val countries: List<MullvadCountry> = emptyList(),
    val loading: Boolean = false,
    val loadError: String? = null,
    val query: String = "",
    val selected: Set<String> = emptySet(),
    /** Country codes and "country-city" keys. */
    val expanded: Set<String> = emptySet(),
    val importing: Boolean = false,
) {
    sealed interface Row {
        val key: String
        data class Country(val country: MullvadCountry, val selection: Selection, val chosen: Int, val expanded: Boolean) : Row {
            override val key get() = country.code
        }
        data class City(val country: MullvadCountry, val city: MullvadCity, val selection: Selection, val chosen: Int, val expanded: Boolean) : Row {
            override val key get() = cityKey(country, city)
        }
        data class Relay(val relay: MullvadRelay, val selected: Boolean) : Row {
            override val key get() = relay.hostname
        }
    }

    /** Countries, cities and servers matching [query], each level cut down to its matches. */
    val visible: List<MullvadCountry>
        get() {
            val q = query.trim().lowercase()
            if (q.isEmpty()) return countries
            return countries.mapNotNull { country ->
                if (q in country.name.lowercase() || q == country.code) return@mapNotNull country
                country.copy(
                    cities = country.cities.mapNotNull { city ->
                        if (q in city.name.lowercase()) city
                        else city.copy(relays = city.relays.filter { q in it.hostname }).takeIf { it.relays.isNotEmpty() }
                    },
                ).takeIf { it.cities.isNotEmpty() }
            }
        }

    /** The flat list the screen shows; a search opens everything it found. */
    fun rows(): List<Row> {
        val searching = query.isNotBlank()
        return visible.flatMap { country ->
            val open = searching || country.code in expanded
            listOf(row(country, open)) + if (!open) emptyList() else country.cities.flatMap { city ->
                val cityOpen = searching || cityKey(country, city) in expanded
                listOf(row(country, city, cityOpen)) +
                    if (cityOpen) city.relays.map { Row.Relay(it, it.hostname in selected) } else emptyList()
            }
        }
    }

    /** Ticks all of [relays] unless they all are already; then unticks them. */
    fun toggle(relays: List<MullvadRelay>): MullvadPicker {
        val names = relays.map { it.hostname }
        return copy(selected = if (selected.containsAll(names)) selected - names.toSet() else selected + names)
    }

    fun toggleExpanded(key: String) = copy(expanded = if (key in expanded) expanded - key else expanded + key)

    /** The ticked servers with their city, in list order. */
    val chosen: List<Pair<MullvadCity, MullvadRelay>>
        get() = countries.flatMap { country -> country.cities.flatMap { city -> city.relays.filter { it.hostname in selected }.map { city to it } } }

    private fun row(country: MullvadCountry, open: Boolean): Row.Country {
        val relays = country.relays
        val count = relays.count { it.hostname in selected }
        return Row.Country(country, selection(count, relays.size), count, open)
    }

    private fun row(country: MullvadCountry, city: MullvadCity, open: Boolean): Row.City {
        val count = city.relays.count { it.hostname in selected }
        return Row.City(country, city, selection(count, city.relays.size), count, open)
    }

    private fun selection(count: Int, total: Int) = when (count) {
        0 -> Selection.NONE
        total -> Selection.ALL
        else -> Selection.SOME
    }

    companion object {
        fun cityKey(country: MullvadCountry, city: MullvadCity) = "${country.code}-${city.code}"
    }
}
