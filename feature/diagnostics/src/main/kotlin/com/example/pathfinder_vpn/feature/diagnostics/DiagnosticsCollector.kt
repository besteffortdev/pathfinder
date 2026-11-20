package com.example.pathfinder_vpn.feature.diagnostics

import android.content.Context
import android.content.RestrictionsManager
import android.os.Build
import android.os.Bundle
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.database.ConnectionHistoryRepository
import com.example.pathfinder_vpn.core.database.FailoverGroupRepository
import com.example.pathfinder_vpn.core.database.FirewallRuleRepository
import com.example.pathfinder_vpn.core.database.ImportHistoryRepository
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.Transport
import com.example.pathfinder_vpn.core.model.label
import com.example.pathfinder_vpn.core.model.secretRefs
import com.example.pathfinder_vpn.core.secrets.SecretStore
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import com.example.pathfinder_vpn.tunnel.orchestrator.HealthStatusSource
import com.example.pathfinder_vpn.tunnel.orchestrator.SystemVpnStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * A support bundle: versions, effective settings and policy, profiles without secrets, the
 * connection and import history, and this app's logs (engines included). Everything goes through
 * [Redactor] before it is written.
 */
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
) {
    /** Writes the bundle to the cache and returns it; older bundles are deleted. */
    suspend fun collect(): File = withContext(Dispatchers.IO) {
        val all = profiles.observeAll().first()
        val redactor = Redactor(secretValues(all))
        val dir = File(context.cacheDir, DIR).apply { deleteRecursively(); mkdirs() }
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val file = File(dir, "pathfinder-diagnostics-$stamp.zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(redactor.redact(text).toByteArray())
                zip.closeEntry()
            }
            add("summary.txt", summary(all))
            add("connection-history.txt", connectionHistory())
            add("import-history.txt", importHistory())
            add("logcat.txt", logcat())
            File(context.cacheDir, CHARON_LOG).takeIf { it.isFile }?.let { add("charon.log", it.readText().takeLast(MAX_LOG_CHARS)) }
        }
        file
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

    private suspend fun summary(all: List<Profile>): String = buildString {
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        section("App")
        line("Version", "${pkg.versionName} (${pkg.longVersionCode})")
        line("Created", LocalDateTime.now(ZoneId.systemDefault()).toString())
        line("Engines", BuildConfig.ENGINE_VERSIONS)
        section("Device")
        line("Model", "${Build.MANUFACTURER} ${Build.MODEL}")
        line("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), patch ${Build.VERSION.SECURITY_PATCH}")
        line("ABIs", Build.SUPPORTED_ABIS.joinToString())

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
        val raw = context.getSystemService(RestrictionsManager::class.java)?.applicationRestrictions ?: Bundle()
        if (raw.isEmpty) appendLine("None")
        raw.keySet().sorted().forEach { key ->
            val value = raw.get(key)
            line(key, if (key == "provisioning_payload") "(set, ${value.toString().length} characters)" else value.describe())
        }
        policy.problems.value.forEach { line("Ignored", it) }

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

    private suspend fun connectionHistory() = history.recent().joinToString("\n") { "${it.at.local()}  ${it.kind.name.padEnd(20)} ${it.describe()}" }

    private suspend fun importHistory() = imports.observeRecent().first().joinToString("\n") {
        val notes = (it.errors.map { e -> "  error: $e" } + it.warnings.map { w -> "  warning: $w" }).joinToString("") { n -> "\n$n" }
        "${it.importedAt.local()}  ${it.source} ${it.fileName}: ${it.status}, ${it.profilesImported} imported, " +
            "${it.profilesUnchanged} unchanged, ${it.profilesRemoved} removed$notes"
    }

    /** Apps read only their own log lines, which include the engines (they run in this process). */
    private fun logcat(): String = try {
        val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-b", "main,system,crash", "-t", LOG_LINES.toString())
            .redirectErrorStream(true)
            .start()
        val text = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor(5, TimeUnit.SECONDS)
        text
    } catch (e: Exception) {
        "Could not read the log: ${e.message}"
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
        const val LOG_LINES = 20_000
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

private fun Any?.describe(): String = when (this) {
    is Array<*> -> joinToString(prefix = "[", postfix = "]") { it.describe() }
    is Bundle -> keySet().sorted().joinToString(prefix = "{", postfix = "}") { "$it=${get(it).describe()}" }
    else -> toString()
}

private fun java.time.Instant.local() = LocalDateTime.ofInstant(this, ZoneId.systemDefault()).toString()
