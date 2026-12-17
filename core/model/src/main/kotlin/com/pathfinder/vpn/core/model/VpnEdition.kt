package com.pathfinder.vpn.core.model

/** Distribution restrictions are independent of cryptographic module validation. */
enum class VpnEdition {
    STANDARD, ENTERPRISE_PILOT;

    fun restrict(policy: ManagedPolicy): ManagedPolicy {
        if (this == STANDARD) return policy
        return policy.copy(
            allowedProtocols = if (policy.allows(Protocol.IKEV2)) setOf(Protocol.IKEV2) else emptySet(),
            allowUserProfiles = false,
            killSwitch = KillSwitchMode.ON_LOCKED,
            blockOnStop = true,
        )
    }

    /** Shared by provisioning, connection planning and the final engine start. */
    fun rejection(profile: Profile): String? {
        if (this == STANDARD) return null
        val ike = profile.settings as? ProtocolSettings.Ikev2
        return when {
            profile.protocol != Protocol.IKEV2 || ike == null -> "Enterprise Pilot requires IKEv2"
            profile.source != ProfileSource.MANAGED_CONFIG || !profile.locked -> "Use a locked MDM profile"
            profile.network.transport != null -> "Enterprise Pilot requires a direct tunnel"
            ike.auth !is ProtocolSettings.Ikev2.Auth.Certificate || ike.auth.clientCert.keyChainAlias.isBlank() ->
                "Enterprise Pilot requires a client certificate"
            ike.remoteId.isNullOrBlank() -> "Set the expected IKE server identity"
            ike.ikeProposal != IKE || ike.espProposal != ESP || ike.postQuantum != ProtocolSettings.Ikev2.PostQuantum.OFF ->
                "Enterprise Pilot requires IKE $IKE and ESP $ESP without additional proposals"
            else -> null
        }
    }

    companion object {
        const val IKE = "aes256gcm16-prfsha384-ecp384"
        const val ESP = "aes256gcm16-ecp384"
    }
}
