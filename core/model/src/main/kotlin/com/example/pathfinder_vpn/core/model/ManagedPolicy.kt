package com.example.pathfinder_vpn.core.model

/**
 * What the MDM set through managed configurations (design section 9.1). Every field defaults to
 * "not managed", so an unmanaged device behaves exactly as before.
 * Precedence everywhere: managed config > imported file > user setting.
 */
data class ManagedPolicy(
    /** A full provisioning file, imported as the desired state of the managed profiles. */
    val provisioningPayload: String? = null,
    val provisioningDirectory: String? = null,
    val deleteAfterImport: Boolean? = null,
    /** Only `profile:<id>` targets are applied until failover groups exist. */
    val defaultProfileId: String? = null,
    val autoConnectOnBoot: Boolean = false,
    val allowUserProfiles: Boolean = true,
    val allowProfileSwitch: Boolean = true,
    val allowUserDisconnect: Boolean = true,
    /** Null means every protocol. */
    val allowedProtocols: Set<Protocol>? = null,
    val theme: ThemeMode? = null,
) {
    val isManaged: Boolean get() = this != ManagedPolicy()

    fun allows(protocol: Protocol) = allowedProtocols?.contains(protocol) ?: true
}

/**
 * The profile Home shows as selected and that always-on and the QS tile connect to.
 * [chosen] is the last choice stored on the device (by the user or an imported file).
 */
fun effectiveDefaultProfileId(profiles: List<Profile>, chosen: String?, policy: ManagedPolicy): String? {
    val usable = profiles.filter { policy.allows(it.protocol) }
    fun valid(id: String?) = id?.takeIf { wanted -> usable.any { it.id == wanted } }
    val managed = valid(policy.defaultProfileId)
    return (if (policy.allowProfileSwitch) null else managed) ?: valid(chosen) ?: managed ?: usable.firstOrNull()?.id
}
