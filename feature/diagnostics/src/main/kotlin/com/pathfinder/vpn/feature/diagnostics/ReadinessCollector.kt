package com.pathfinder.vpn.feature.diagnostics

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyProperties
import android.system.Os
import com.pathfinder.vpn.core.designsystem.appString
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.TunnelState
import com.pathfinder.vpn.core.model.VpnEdition
import com.pathfinder.vpn.core.model.label
import com.pathfinder.vpn.core.secrets.storageKeyInfo
import com.pathfinder.vpn.tunnel.api.EngineRegistry
import com.pathfinder.vpn.tunnel.api.EngineState
import com.pathfinder.vpn.tunnel.orchestrator.ConnectionManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import java.security.Security
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class ReadinessCollector @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: ConnectionManager,
    private val engines: EngineRegistry,
) {
    private fun text(id: Int) = appString(id)

    internal suspend fun snapshot(): ReadinessReport = withContext(Dispatchers.IO) {
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        val soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE
        val kernel = Os.uname().release
        val candidate = samsungKernelCandidate(Build.MODEL, soc, kernel)
        val strongBox = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        val pilot = engines.edition == VpnEdition.ENTERPRISE_PILOT
        val checks = CryptoChecks.run().map { check ->
            val result = when (check.result) {
                CryptoChecks.Result.MATCH -> R.string.diag_ready_pass
                CryptoChecks.Result.MISMATCH -> R.string.diag_ready_fail
                CryptoChecks.Result.UNAVAILABLE -> R.string.diag_ready_unknown
            }
            check.algorithm to listOfNotNull(text(result), check.provider).joinToString(" · ")
        }
        val hash = apkHash()
        val sections = listOf(
            tunnel(),
            ReportSection(text(R.string.diag_ready_crypto), checks, text(R.string.diag_ready_limits)),
            ReportSection(text(R.string.diag_ready_keystore), listOf(
                text(R.string.diag_ready_storage) to keyDescription(),
                text(R.string.diag_ready_hw_feature) to text(if (strongBox) R.string.diag_ready_advertised else R.string.diag_ready_absent),
            )),
            ReportSection(text(R.string.diag_ready_android), listOf(
                text(R.string.diag_ready_device) to "${Build.MANUFACTURER} ${Build.MODEL} · $soc",
                "Android" to "${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT} · ${Build.DISPLAY}",
                text(R.string.diag_ready_patch) to Build.VERSION.SECURITY_PATCH,
                text(R.string.diag_ready_kernel) to kernel,
                text(R.string.diag_ready_mapping) to text(if (candidate) R.string.diag_ready_candidate else R.string.diag_ready_unmapped),
                "CMVP" to "https://csrc.nist.gov/projects/cryptographic-module-validation-program/certificate/5253",
            )),
            ReportSection(text(R.string.diag_ready_app), listOf(
                text(R.string.diag_ready_time) to Instant.now().toString(),
                text(R.string.diag_ready_edition) to text(if (pilot) R.string.diag_ready_pilot else R.string.diag_ready_standard),
                text(R.string.diag_ready_version) to "${pkg.versionName} (${pkg.longVersionCode}) · ${context.packageName}",
                "APK SHA-256" to hash,
                text(R.string.diag_ready_engines) to engines.protocols.sortedBy { it.ordinal }.joinToString { it.label() },
                text(R.string.diag_ready_native) to nativeVersions(engines.edition),
            )),
            ReportSection(
                text(R.string.diag_ready_providers),
                Security.getProviders().mapIndexed { index, provider -> (index + 1).toString() to CryptoChecks.providerLabel(provider) },
                text(R.string.diag_ready_provider_note),
            ),
        )
        ReadinessReport(text(R.string.diag_ready_title), text(R.string.diag_ready_status) + ". " + text(R.string.diag_ready_scope), sections)
    }

    private suspend fun tunnel(): ReportSection {
        val session = connection.state.value
        val engine = if (session is TunnelState.Connected) {
            engines.protocols.mapNotNull { engines[it] }.singleOrNull { it.state.value is EngineState.Connected }
        } else null
        val algorithms = if (engine?.protocol == Protocol.WIREGUARD) text(R.string.diag_ready_fixed)
            else engine?.algorithms()?.joinToString("\n").orEmpty()
        val current = engine?.takeIf { connection.state.value == session && it.state.value is EngineState.Connected }
        val unknown = text(R.string.diag_ready_unknown)
        return ReportSection(text(R.string.diag_ready_tunnel), listOf(
            text(R.string.diag_ready_protocol) to (current?.protocol?.label() ?: if (session is TunnelState.Connected) unknown else text(R.string.diag_ready_no_session)),
            text(R.string.diag_ready_transforms) to (algorithms.takeIf { current != null && it.isNotEmpty() } ?: unknown),
            text(R.string.diag_ready_approval) to text(R.string.diag_ready_unverified),
        ))
    }

    @Suppress("DEPRECATION")
    private fun keyDescription(): String {
        return try {
            val info = storageKeyInfo() ?: return text(R.string.diag_ready_none)
            val level = if (Build.VERSION.SDK_INT >= 31) {
                when (info.securityLevel) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> "StrongBox"
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> text(R.string.diag_ready_tee)
                    KeyProperties.SECURITY_LEVEL_SOFTWARE -> text(R.string.diag_ready_sw)
                    KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> text(R.string.diag_ready_hw)
                    else -> text(R.string.diag_ready_unknown)
                }
            } else text(if (info.isInsideSecureHardware) R.string.diag_ready_hw else R.string.diag_ready_sw)
            "AES-${info.keySize} · $level"
        } catch (_: Exception) {
            text(R.string.diag_ready_unknown)
        }
    }

    private suspend fun apkHash(): String = try {
        val sha = MessageDigest.getInstance("SHA-256")
        File(context.applicationInfo.sourceDir).inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val size = input.read(buffer)
                if (size < 0) break
                sha.update(buffer, 0, size)
            }
        }
        sha.digest().toHexString()
    } catch (_: java.io.IOException) {
        text(R.string.diag_ready_unknown)
    }
}

internal fun nativeVersions(edition: VpnEdition): String =
    if (edition == VpnEdition.STANDARD) BuildConfig.ENGINE_VERSIONS else BuildConfig.ENGINE_VERSIONS.split(", ")
        .filter { it.startsWith("OpenSSL ") || it.startsWith("strongSwan ") }.joinToString()
