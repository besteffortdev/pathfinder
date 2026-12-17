package com.pathfinder.vpn.feature.diagnostics

import android.content.Context
import android.content.RestrictionsManager
import android.os.Build
import com.pathfinder.vpn.config.managed.ManagedPolicyRepository
import com.pathfinder.vpn.core.database.ConnectionHistoryRepository
import com.pathfinder.vpn.core.database.FailoverGroupRepository
import com.pathfinder.vpn.core.database.FirewallRuleRepository
import com.pathfinder.vpn.core.database.ImportHistoryRepository
import com.pathfinder.vpn.core.database.ProfileRepository
import com.pathfinder.vpn.core.datastore.SettingsRepository
import com.pathfinder.vpn.core.model.ConnectionEvent
import com.pathfinder.vpn.core.model.VpnEdition
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.ProtocolSettings
import com.pathfinder.vpn.core.model.Transport
import com.pathfinder.vpn.core.model.label
import com.pathfinder.vpn.core.model.secretRefs
import com.pathfinder.vpn.core.secrets.SecretStore
import com.pathfinder.vpn.tunnel.orchestrator.ConnectionManager
import com.pathfinder.vpn.tunnel.orchestrator.HealthStatusSource
import com.pathfinder.vpn.tunnel.orchestrator.SystemVpnStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.Reader
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Shares versions and event times by default. Only an explicit request reads profiles, keys and logs. */
class DiagnosticsCollector @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profiles: ProfileRepository,
    private val groups: FailoverGroupRepository,
    private val firewall: FirewallRuleRepository,
    private val history: ConnectionHistoryRepository,
    private val imports: ImportHistoryRepository,
    private val settings: SettingsRepository,
    private val policy: ManagedPolicyRepository,
    private val connection: ConnectionManager,
    private val health: HealthStatusSource,
    private val systemVpn: SystemVpnStatus,
    private val secrets: SecretStore,
    private val edition: VpnEdition,
) {
    /** Writes the bundle to the cache and returns it; older bundles are deleted. */
    suspend fun collect(detailed: Boolean = false): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, DIR).apply { deleteRecursively(); mkdirs() }
        val file = File.createTempFile("pathfinder-diagnostics-", ".zip", dir)
        var complete = false
        try {
            val events = history.recent()
            val versions = versions()
            file.outputStream().use { output ->
                writeDiagnostics(output, versions, events, detailed) { add ->
                    val all = profiles.observeAll().first()
                    val redactor = Redactor(secretValues(all))
                    fun filtered(name: String, text: String) = add(name, redactor.redact(text))
                    filtered("summary.txt", versions + summary(all))
                    filtered("connection-history.txt", events.joinToString("\n") { "${it.at.local()}  ${it.kind.name.padEnd(20)} ${it.describe()}" })
                    filtered("import-history.txt", importHistory())
                    filtered("logcat.txt", logcat())
                    File(context.cacheDir, CHARON_LOG).takeIf { it.isFile }?.let {
                        val log = try {
                            it.bufferedReader().use { reader -> reader.readBoundedLog(MAX_LOG_CHARS) }
                        } catch (_: IOException) {
                            "Log unavailable"
                        }
                        filtered("charon.log", log)
                    }
                }
            }
            complete = true
            file
        } finally {
            if (!complete) file.delete()
        }
    }

    private suspend fun secretValues(all: List<Profile>): List<String> {
        val stored = all.flatMap { it.secretRefs() }.mapNotNull { secrets.get(it) }
        // IKEv2 user names are stored in the clear; they identify a person all the same.
        return stored + ikev2Usernames(all)
    }

    private fun ikev2Usernames(all: List<Profile>) = all.mapNotNull {
        when (val auth = (it.settings as? ProtocolSettings.Ikev2)?.auth) {
            is ProtocolSettings.Ikev2.Auth.EapMschapv2 -> auth.username
            is ProtocolSettings.Ikev2.Auth.EapMd5 -> auth.username
            is ProtocolSettings.Ikev2.Auth.CertificateAndEap -> auth.username
            else -> null
        }
    }

    private fun versions(): String = buildString {
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        section("App")
        line("Version", "${pkg.versionName} (${pkg.longVersionCode})")
        line("Created", LocalDateTime.now(ZoneId.systemDefault()).toString())
        line("Engines", nativeVersions(edition))
        section("Device")
        line("Model", "${Build.MANUFACTURER} ${Build.MODEL}")
        line("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), patch ${Build.VERSION.SECURITY_PATCH}")
        line("ABIs", Build.SUPPORTED_ABIS.joinToString())
    }

    private suspend fun summary(all: List<Profile>): String = buildString {
        section("Connection")
        line("State", connection.state.value.toString())
        line("System VPN", systemVpn.state.value?.let { "always-on ${it.alwaysOn}, block connections without VPN ${it.lockdown}" } ?: "unknown (the VPN service has not run)")
        health.status.value?.let {
            line("Health check", "${it.check}, last passed ${it.lastPassed}, ${it.failures} of ${it.failuresAllowed} failures, every ${it.interval.seconds} s")
        }

        section("Settings")
        val current = settings.settings.first()
        appendLine(current.toString())

        section("Managed configuration")
        val keys = context.getSystemService(RestrictionsManager::class.java)?.applicationRestrictions?.keySet().orEmpty()
        line("Configured keys", keys.sorted().joinToString())
        line("Ignored entries", policy.problems.value.size.toString())

        section("Profiles (${all.size})")
        all.forEach { line(it.name, it.describe()) }
        val groupList = groups.observeAll().first()
        section("Failover groups (${groupList.size})")
        groupList.forEach { group ->
            val names = group.profileIds.map { id -> all.firstOrNull { it.id == id }?.name ?: "missing $id" }
            line(group.name, "${group.source}${if (group.locked) ", locked" else ""}: ${names.joinToString(" → ")}; ${group.policy}")
        }
        section("Firewall")
        line("Rules", firewall.observeAll().first().size.toString())
    }

    private suspend fun importHistory() = imports.observeRecent().first().joinToString("\n") {
        val notes = (it.errors.map { e -> "  error: $e" } + it.warnings.map { w -> "  warning: $w" }).joinToString("") { n -> "\n$n" }
        "${it.importedAt.local()}  ${it.source} ${it.fileName}: ${it.status}, ${it.profilesImported} imported, " +
            "${it.profilesUnchanged} unchanged, ${it.profilesRemoved} removed$notes"
    }

    /** Apps read only their own log lines, which include the engines (they run in this process). */
    private suspend fun logcat(): String = try {
        coroutineScope {
            val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-b", "main,system,crash", "-t", LOG_LINES.toString())
                .redirectErrorStream(true)
                .start()
            try {
                val reader = async(Dispatchers.IO) {
                    process.inputStream.bufferedReader().use { it.readBoundedLog(MAX_LOG_CHARS) }
                }
                withTimeoutOrNull(5.seconds) { reader.await() } ?: "Log timed out"
            } finally {
                process.destroyForcibly()
            }
        }
    } catch (_: IOException) {
        "Log unavailable"
    }

    private fun Profile.describe(): String {
        val where = when (val s = settings) {
            is ProtocolSettings.WireGuard -> s.peers.joinToString { it.endpoint }
            is ProtocolSettings.OpenVpn -> s.ovpnConfig.lineSequence().filter { it.trim().startsWith("remote ") }.joinToString { it.trim().removePrefix("remote ") }
            is ProtocolSettings.Ikev2 -> "${s.server}:${s.port}, ${s.auth::class.simpleName}, post-quantum ${s.postQuantum}"
            is ProtocolSettings.SslVpn -> "${s.flavor} ${s.server}"
            is ProtocolSettings.Netbird -> "${s.managementUrl}, setup key ${if (s.setupKeyRef != null) "yes" else "no"}"
            is ProtocolSettings.Tailscale -> "${s.controlUrl}, auth key ${if (s.authKeyRef != null) "yes" else "no"}"
            is ProtocolSettings.Zerotier -> "network ${s.networkId}, default route ${s.allowDefault}, global ${s.allowGlobal}, DNS ${s.allowDns}, " +
                "${if (s.planet != null) "custom planet" else "default planet"}, ${s.moons.size} moons"
        }
        val flags = listOfNotNull(source.name, "locked".takeIf { locked }, "disabled".takeIf { !enabled }).joinToString()
        // The URL's path may be the relay server's secret: scheme and host only.
        val relay = when (val t = network.transport) {
            null -> ""
            is Transport.WebSocket -> "; via WebSocket ${t.url.substringBefore("://")}://${t.url.substringAfter("://").substringBefore('/')}" +
                " (target ${t.target ?: "default"}, ${t.mode}${if (t.serverCertPin != null) ", pinned" else ""})"
        }
        return "${protocol.label()}, $where ($flags); split tunnel ${network.splitTunnel.appMode}, " +
            "${network.splitTunnel.includedRoutes.size} included, ${network.splitTunnel.excludedRoutes.size} excluded routes$relay"
    }

    private companion object {
        const val DIR = "diagnostics"
        const val CHARON_LOG = "charon.log"
        const val LOG_LINES = 3_000
        const val MAX_LOG_CHARS = 2_000_000
    }
}

private fun StringBuilder.section(title: String) {
    if (isNotEmpty()) appendLine()
    appendLine("== $title ==")
}

private fun StringBuilder.line(name: String, value: String) {
    appendLine("$name: $value")
}

internal suspend fun writeDiagnostics(
    output: OutputStream,
    versions: String,
    events: List<ConnectionEvent>,
    detailed: Boolean = false,
    details: suspend (add: (String, String) -> Unit) -> Unit,
) {
    ZipOutputStream(output).use { zip ->
        fun add(name: String, text: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(text.toByteArray())
            zip.closeEntry()
        }
        if (detailed) {
            details(::add)
        } else {
            add("summary.txt", versions)
            add("connection-history.txt", events.joinToString("\n") { "${it.at}  ${it.kind.name}" })
        }
    }
}

/** Omit oversized logs entirely so a partial credential or key block never reaches the redactor. */
internal fun Reader.readBoundedLog(limit: Int): String {
    val result = StringBuilder()
    val buffer = CharArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = read(buffer)
        if (count < 0) return result.toString()
        if (count > limit - result.length) return "Log omitted (size limit)"
        result.appendRange(buffer, 0, count)
    }
}

private fun java.time.Instant.local() = LocalDateTime.ofInstant(this, ZoneId.systemDefault()).toString()
