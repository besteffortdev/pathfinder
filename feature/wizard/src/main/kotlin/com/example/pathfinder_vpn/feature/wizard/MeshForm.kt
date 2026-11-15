package com.example.pathfinder_vpn.feature.wizard

import androidx.annotation.StringRes
import com.example.pathfinder_vpn.core.designsystem.appString
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.SecretRef
import java.net.URI

/** What differs between the mesh VPNs on the wizard page. */
enum class Mesh(
    val protocol: Protocol,
    val title: String,
    val defaultServer: String,
    @StringRes val serverLabel: Int,
    @StringRes val serverHelp: Int,
    val serverExample: String,
    @StringRes val keyLabel: Int,
    @StringRes val keyHelp: Int,
    @StringRes val console: Int,
    val maxNameLength: Int,
) {
    NETBIRD(
        Protocol.NETBIRD, "NetBird", ProtocolSettings.Netbird.DEFAULT_MANAGEMENT_URL,
        R.string.wizard_server_url_empty_netbird_cloud, R.string.wizard_the_management_url_of_a_self, "https://netbird.example.com",
        R.string.wizard_setup_key, R.string.wizard_a_key_from_the_dashboard_setup,
        R.string.wizard_dashboard, 64,
    ),
    TAILSCALE(
        Protocol.TAILSCALE, "Tailscale", ProtocolSettings.Tailscale.DEFAULT_CONTROL_URL,
        R.string.wizard_control_server_url_empty_tailscale, R.string.wizard_a_headscale_or_other_control_server, "https://headscale.example.com",
        R.string.wizard_auth_key, R.string.wizard_a_pre_authorized_key_settings_keys,
        R.string.wizard_admin_console, 63,
    ),
    ;

    companion object {
        fun of(protocol: Protocol): Mesh? = entries.firstOrNull { it.protocol == protocol }
    }
}

/**
 * The mesh VPN page: a device name and the browser sign-in to the vendor's service; "Manual
 * setup" ([manual]) adds the server URL and a join key (NetBird setup key, Tailscale auth key).
 */
data class MeshForm(
    val mesh: Mesh = Mesh.NETBIRD,
    /** Empty: the vendor's service. */
    val serverUrl: String = "",
    val key: String = "",
    val deviceName: String = "",
    /** The "Manual setup" page. */
    val manual: Boolean = false,
) {
    /** Why Next or Sign in is not possible yet, or null. */
    val missing: String?
        get() = when {
            serverUrl.isNotBlank() && !isServerUrl(serverUrl.trim()) ->
                appString(R.string.wizard_the_server_must_be_an_https, mesh.serverExample)
            key.trim().any(Char::isWhitespace) -> appString(R.string.wizard_the_must_not_contain_spaces, appString(mesh.keyLabel).lowercase())
            deviceName.trim().length > mesh.maxNameLength -> appString(R.string.wizard_the_device_name_can_be_at, mesh.maxNameLength)
            else -> null
        }

    /** Manual setup with a key registers on the first connection; without one, the page signs in. */
    val signsIn: Boolean get() = !manual || key.isBlank()

    val server: String get() = serverUrl.trim().ifEmpty { mesh.defaultServer }

    /** The server's host, or the vendor's name for its own service. */
    val suggestedName: String
        get() = serverUrl.trim().takeIf { it.isNotEmpty() }
            ?.let { runCatching { URI(it).host }.getOrNull() }
            ?: mesh.title

    suspend fun toSettings(secret: suspend (String) -> SecretRef): ProtocolSettings {
        val keyRef = key.trim().takeIf { manual && it.isNotEmpty() }?.let { secret(it) }
        val name = deviceName.trim().ifEmpty { null }
        return when (mesh) {
            Mesh.NETBIRD -> ProtocolSettings.Netbird(managementUrl = server, setupKeyRef = keyRef, deviceName = name)
            Mesh.TAILSCALE -> ProtocolSettings.Tailscale(controlUrl = server, authKeyRef = keyRef, deviceName = name)
        }
    }

    companion object {
        /** The manual page with a saved profile's values; null for other protocols. */
        fun from(settings: ProtocolSettings, key: String?): MeshForm? {
            val (mesh, url, name) = when (settings) {
                is ProtocolSettings.Netbird -> Triple(Mesh.NETBIRD, settings.managementUrl, settings.deviceName)
                is ProtocolSettings.Tailscale -> Triple(Mesh.TAILSCALE, settings.controlUrl, settings.deviceName)
                else -> return null
            }
            return MeshForm(mesh, url.takeIf { it != mesh.defaultServer }.orEmpty(), key.orEmpty(), name.orEmpty(), manual = true)
        }

        private fun isServerUrl(text: String): Boolean {
            val uri = runCatching { URI(text) }.getOrNull() ?: return false
            return uri.scheme?.lowercase() in setOf("https", "http") && !uri.host.isNullOrEmpty()
        }
    }
}

/** The wizard's browser sign-in. */
sealed interface MeshSignInState {
    data object Idle : MeshSignInState

    /** [url]: the page to show, once the client has it. */
    data class Waiting(val url: String?) : MeshSignInState
}
