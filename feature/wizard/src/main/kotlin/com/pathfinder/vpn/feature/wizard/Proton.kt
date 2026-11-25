package com.pathfinder.vpn.feature.wizard

import java.io.IOException
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The API answered with an error [code] (Proton's own codes, 9001 = human verification). */
class ProtonError(val code: Int, message: String, val details: JsonObject? = null) : Exception(message)

/**
 * Proton VPN's account API, as its own clients use it: SRP sign-in (and 2FA), the plan's tier,
 * the server list, and a persistent WireGuard certificate (what account.protonvpn.com creates
 * for downloaded configurations). Blocking: call on an IO thread.
 */
object Proton {
    private const val BASE = "https://vpn-api.proton.me"

    /** Proton's own Python library sends this when its caller names no app; custom names are refused. */
    /**
     * How the app names itself to Proton: honestly, in the form Proton's SDK asks third-party apps
     * to use (`external-<product>-<name>@<semver>-<channel>`). "Other" (python-proton-core's default)
     * got error 2028 "unusual activity" or a CAPTCHA; this one gets ordinary answers.
     */
    fun appVersion(versionName: String?): String {
        val semver = versionName?.let { Regex("""^\d+\.\d+\.\d+""").find(it)?.value } ?: "0.0.0"
        return "external-vpn-pathfinder_vpn@$semver-stable"
    }

    @Volatile var appVersion: String = appVersion(null)
    private const val USER_AGENT = "PathfinderVPN (Android)"

    /** What Proton's WireGuard configurations use. */
    const val ADDRESS = "10.2.0.2/32"
    const val DNS = "10.2.0.1"
    const val PORT = 51820

    /** A year, the longest Proton grants a persistent certificate. */
    private const val CERT_MINUTES = 365 * 24 * 60

    private const val HUMAN_VERIFICATION = 9001

    private val json = Json { ignoreUnknownKeys = true }

    data class Session(val uid: String, val accessToken: String, val scopes: List<String>)

    sealed interface Login {
        data class Done(val session: Session) : Login
        /** The account has an authenticator app: [twoFactor] with its code. */
        data class TwoFactor(val session: Session) : Login
        /** Proton wants a CAPTCHA solved at [url] before it signs in. */
        data class Captcha(val url: String) : Login
    }

    /** NetShield, Proton's DNS filter, is chosen when the certificate is made. */
    enum class NetShield(val level: Int) { OFF(0), MALWARE(1), MALWARE_ADS_TRACKERS(2) }

    /** [humanToken]: what the CAPTCHA page gave, for the retry after [Login.Captcha]. */
    fun login(username: String, password: String, humanToken: String? = null): Login {
        val verification = humanToken?.let {
            mapOf("x-pm-human-verification-token" to it, "x-pm-human-verification-token-type" to "captcha")
        }.orEmpty()
        try {
            val info = call("POST", "/auth/info", buildJsonObject { put("Username", username) })
            val modulus = try {
                ProtonModulus.open(info.text("Modulus"))
            } catch (e: GeneralSecurityException) {
                throw IOException("Proton's sign-in data failed its signature check (${e.message})")
            }
            val proofs = ProtonSrp.proofs(
                version = info.int("Version"),
                password = password,
                salt = decode(info.text("Salt")),
                modulus = modulus,
                serverEphemeral = decode(info.text("ServerEphemeral")),
            )
            val auth = call(
                "POST",
                "/auth",
                buildJsonObject {
                    put("Username", username)
                    put("ClientEphemeral", encode(proofs.clientEphemeral))
                    put("ClientProof", encode(proofs.clientProof))
                    put("SRPSession", info.text("SRPSession"))
                },
                headers = verification,
            )
            // Proves the server knew the password verifier: not an impostor.
            if (!MessageDigest.isEqual(decode(auth.text("ServerProof")), proofs.expectedServerProof)) {
                throw IOException("Proton's answer failed the sign-in check")
            }
            val session = Session(auth.text("UID"), auth.text("AccessToken"), auth.strings("Scopes"))
            if ("twofactor" !in session.scopes || "vpn" in session.scopes) return Login.Done(session)
            val totp = (auth["2FA"] as? JsonObject)?.get("TOTP")?.jsonPrimitive?.intOrNull ?: 1
            if (totp == 0) {
                logout(session)
                throw IOException("This account signs in with a security key only; the app supports authenticator codes")
            }
            return Login.TwoFactor(session)
        } catch (e: ProtonError) {
            val challenge = e.details?.get("HumanVerificationToken")?.jsonPrimitive?.contentOrNull
            val methods = e.details?.get("HumanVerificationMethods")?.let { runCatching { it.jsonArray.map { m -> m.jsonPrimitive.content } }.getOrNull() }
            if (e.code == HUMAN_VERIFICATION && challenge != null && (methods == null || "captcha" in methods)) {
                return Login.Captcha("$BASE/core/v4/captcha?Token=$challenge")
            }
            throw e
        }
    }

    fun twoFactor(session: Session, code: String): Session {
        val answer = call("POST", "/auth/2fa", buildJsonObject { put("TwoFactorCode", code.trim()) }, session)
        return session.copy(scopes = answer.strings("Scopes").ifEmpty { session.scopes })
    }

    /** 0 = Free, 2 = Plus; servers above it are left out. */
    fun maxTier(session: Session): Int =
        (call("GET", "/vpn/v2", session = session)["VPN"] as? JsonObject)?.get("MaxTier")?.jsonPrimitive?.intOrNull ?: 0

    fun servers(session: Session, maxTier: Int): List<ServerCountry> {
        val (status, body) = Http.request("$BASE/vpn/v1/logicals?SecureCoreFilter=all&WithState=true", headers = headers(session))
        check(status, body)
        return parseLogicals(body, maxTier)
    }

    /** A persistent certificate for [keys]; returns when it expires (Unix seconds), if Proton says. */
    fun certify(session: Session, keys: ProtonKeys, deviceName: String, netShield: NetShield): Long? {
        val answer = call(
            "POST",
            "/vpn/v1/certificate",
            buildJsonObject {
                put("ClientPublicKey", keys.publicKeyPem)
                put("Mode", "persistent")
                put("DeviceName", deviceName)
                put("Duration", "$CERT_MINUTES min")
                // As the website's defaults: strict NAT, VPN Accelerator on, no port forwarding.
                putJsonObject("Features") {
                    put("NetShieldLevel", netShield.level)
                    put("RandomNAT", true)
                    put("SplitTCP", true)
                    put("PortForwarding", false)
                }
            },
            session,
        )
        return answer["ExpirationTime"]?.jsonPrimitive?.longOrNull
    }

    /** Ends the session; the certificate stays valid. Failures don't matter. */
    fun logout(session: Session) {
        runCatching { Http.request("$BASE/auth", method = "DELETE", headers = headers(session)) }
    }

    /** One wg-quick file per server, as Proton's downloads (IPv6 stays inside the tunnel unrouted). */
    fun conf(relay: ServerRelay, privateKey: String): String = buildString {
        appendLine("[Interface]")
        appendLine("PrivateKey = $privateKey")
        appendLine("Address = $ADDRESS")
        appendLine("DNS = $DNS")
        appendLine("[Peer]")
        appendLine("PublicKey = ${relay.publicKey}")
        appendLine("Endpoint = ${relay.ipv4}:$PORT")
        appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
    }

    /**
     * Online servers the plan includes, by exit country and city. Each logical server ("CA#42")
     * becomes one entry, reached through its first online physical server.
     */
    fun parseLogicals(text: String, maxTier: Int): List<ServerCountry> {
        val root = json.parseToJsonElement(text).jsonObject
        data class Entry(val country: String, val city: String, val relay: ServerRelay)
        val entries = (root["LogicalServers"] as? JsonArray).orEmpty().mapNotNull { element ->
            val logical = element as? JsonObject ?: return@mapNotNull null
            val tier = logical.intOrNull("Tier") ?: return@mapNotNull null
            if (tier > maxTier || logical.intOrNull("Status") != 1) return@mapNotNull null
            val physical = (logical["Servers"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.firstOrNull {
                it.intOrNull("Status") == 1 && it.textOrNull("EntryIP") != null && it.textOrNull("X25519PublicKey") != null
            } ?: return@mapNotNull null
            val name = logical.textOrNull("Name") ?: return@mapNotNull null
            val country = logical.textOrNull("ExitCountry") ?: return@mapNotNull null
            val features = logical.intOrNull("Features") ?: 0
            val detail = listOfNotNull(
                logical.textOrNull("EntryCountry")?.takeIf { features and 1 != 0 }?.let { "Secure Core ($it)" },
                "P2P".takeIf { features and 4 != 0 },
                "Tor".takeIf { features and 2 != 0 },
                "Streaming".takeIf { features and 8 != 0 },
                "Free".takeIf { tier == 0 },
            ).joinToString(" · ").ifEmpty { null }
            Entry(
                country = country.uppercase(),
                city = logical.textOrNull("City")?.takeIf { it.isNotBlank() } ?: "",
                relay = ServerRelay(name, physical.textOrNull("EntryIP")!!, physical.textOrNull("X25519PublicKey")!!, detail),
            )
        }
        return entries.groupBy { it.country }.map { (code, inCountry) ->
            val countryName = ServerPicker.countryName(code)
            ServerCountry(
                code = code.lowercase(),
                name = countryName,
                cities = inCountry.groupBy { it.city }.map { (city, inCity) ->
                    ServerCity(
                        code = city.lowercase().ifEmpty { "-" },
                        name = city.ifEmpty { countryName },
                        relays = inCity.map { it.relay }.distinctBy { it.name }.sortedWith(compareBy({ serverPrefix(it.name) }, { serverNumber(it.name) })),
                    )
                }.sortedBy { it.name },
            )
        }.sortedBy { it.name }
    }

    /** "CH-CA#12" sorts by "CH-CA", then 12, so #2 comes before #10. */
    private fun serverPrefix(name: String) = name.substringBefore('#')
    private fun serverNumber(name: String) = name.substringAfter('#', "").toIntOrNull() ?: Int.MAX_VALUE

    private fun call(method: String, path: String, body: JsonObject? = null, session: Session? = null, headers: Map<String, String> = emptyMap()): JsonObject {
        val (status, text) = Http.request(
            url = BASE + path,
            method = method,
            body = body?.toString(),
            contentType = "application/json",
            headers = headers(session) + headers,
        )
        return check(status, text)
    }

    /** The answer as JSON when its Code is a success; Proton's error otherwise. */
    private fun check(status: Int, text: String): JsonObject {
        val answer = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: throw IOException("Proton answered HTTP $status")
        val code = answer.intOrNull("Code") ?: status
        if (code != 1000 && code != 1001) {
            throw ProtonError(code, answer.textOrNull("Error") ?: "HTTP $status (code $code)", answer["Details"] as? JsonObject)
        }
        return answer
    }

    private fun headers(session: Session?): Map<String, String> = buildMap {
        put("x-pm-appversion", appVersion)
        put("User-Agent", USER_AGENT)
        put("Accept", "application/vnd.protonmail.v1+json")
        if (session != null) {
            put("x-pm-uid", session.uid)
            put("Authorization", "Bearer ${session.accessToken}")
        }
    }

    private fun encode(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)
    private fun decode(text: String) = Base64.getDecoder().decode(text.trim())

    private fun JsonObject.textOrNull(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    private fun JsonObject.text(key: String): String = textOrNull(key) ?: throw IOException("Proton's answer has no $key")
    private fun JsonObject.intOrNull(key: String): Int? = (get(key) as? JsonPrimitive)?.intOrNull
    private fun JsonObject.int(key: String): Int = intOrNull(key) ?: throw IOException("Proton's answer has no $key")
    private fun JsonObject.strings(key: String): List<String> =
        (get(key) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
}
