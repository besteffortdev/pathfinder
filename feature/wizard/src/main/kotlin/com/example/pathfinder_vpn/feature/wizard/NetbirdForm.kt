package com.example.pathfinder_vpn.feature.wizard

import com.example.pathfinder_vpn.core.model.ProtocolSettings.Netbird
import com.example.pathfinder_vpn.core.model.SecretRef
import java.net.URI

/**
 * The NetBird page: a device name and the browser sign-in to NetBird's cloud; "Manual setup"
 * ([manual]) adds the server URL and a setup key.
 */
data class NetbirdForm(
    /** Empty: NetBird's cloud. */
    val managementUrl: String = "",
    val setupKey: String = "",
    val deviceName: String = "",
    /** The "Manual setup" page. */
    val manual: Boolean = false,
) {
    /** Why Next or Sign in is not possible yet, or null. */
    val missing: String?
        get() = when {
            managementUrl.isNotBlank() && !isServerUrl(managementUrl.trim()) ->
                "The management server must be an https:// URL, e.g. https://netbird.example.com"
            setupKey.trim().any(Char::isWhitespace) -> "The setup key must not contain spaces"
            deviceName.trim().length > 64 -> "The device name can be at most 64 characters"
            else -> null
        }

    /** Manual setup with a key registers on the first connection; without one, the page signs in. */
    val signsIn: Boolean get() = !manual || setupKey.isBlank()

    val server: String get() = managementUrl.trim().ifEmpty { Netbird.DEFAULT_MANAGEMENT_URL }

    /** The server's host, or "NetBird" for the cloud. */
    val suggestedName: String
        get() = managementUrl.trim().takeIf { it.isNotEmpty() }
            ?.let { runCatching { URI(it).host }.getOrNull() }
            ?: "NetBird"

    suspend fun toSettings(secret: suspend (String) -> SecretRef) = Netbird(
        managementUrl = server,
        setupKeyRef = setupKey.trim().takeIf { manual && it.isNotEmpty() }?.let { secret(it) },
        deviceName = deviceName.trim().ifEmpty { null },
    )

    companion object {
        fun from(settings: Netbird, setupKey: String?) = NetbirdForm(
            managementUrl = settings.managementUrl.takeIf { it != Netbird.DEFAULT_MANAGEMENT_URL }.orEmpty(),
            setupKey = setupKey.orEmpty(),
            deviceName = settings.deviceName.orEmpty(),
            manual = true,
        )

        private fun isServerUrl(text: String): Boolean {
            val uri = runCatching { URI(text) }.getOrNull() ?: return false
            return uri.scheme?.lowercase() in setOf("https", "http") && !uri.host.isNullOrEmpty()
        }
    }
}

/** The wizard's browser sign-in. */
sealed interface NetbirdSignInState {
    data object Idle : NetbirdSignInState

    /** [url]: the page to show, once NetBird has it. */
    data class Waiting(val url: String?) : NetbirdSignInState
}
