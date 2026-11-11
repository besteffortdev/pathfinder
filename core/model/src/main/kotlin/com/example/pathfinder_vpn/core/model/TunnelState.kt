package com.example.pathfinder_vpn.core.model

import java.time.Instant

sealed interface ConnectTarget {
    data class Single(val profileId: String) : ConnectTarget
    data class Group(val groupId: String) : ConnectTarget
}

sealed interface TunnelState {
    data object Disconnected : TunnelState
    data class Connecting(val profileId: String, val attempt: Int, val groupId: String?) : TunnelState
    data class Connected(val profileId: String, val since: Instant, val groupId: String?) : TunnelState
    data class FailingOver(val fromProfileId: String, val toProfileId: String, val reason: String) : TunnelState
    data class Blocking(val reason: String) : TunnelState        // kill switch engaged, no tunnel
    data class Error(val profileId: String?, val reason: String) : TunnelState
}
