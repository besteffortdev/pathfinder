package com.pathfinder.vpn.core.model

import java.time.Instant

sealed interface ConnectTarget {
    data class Single(val profileId: String) : ConnectTarget
    data class Group(val groupId: String) : ConnectTarget

    /** "profile:<id>" or "group:<id>", as in provisioning files and managed configurations. */
    val key: String
        get() = when (this) {
            is Single -> "profile:$profileId"
            is Group -> "group:$groupId"
        }

    companion object {
        fun parse(key: String): ConnectTarget? = when {
            key.startsWith("profile:") -> key.removePrefix("profile:").takeIf { it.isNotBlank() }?.let(::Single)
            key.startsWith("group:") -> key.removePrefix("group:").takeIf { it.isNotBlank() }?.let(::Group)
            else -> null
        }
    }
}

sealed interface TunnelState {
    data object Disconnected : TunnelState

    /** [lastError] is why the previous attempt failed, while retries go on. */
    data class Connecting(val profileId: String, val attempt: Int, val groupId: String?, val lastError: String? = null, val reconnecting: Boolean = false) : TunnelState
    data class Connected(val profileId: String, val since: Instant, val groupId: String?) : TunnelState
    data class FailingOver(val fromProfileId: String, val toProfileId: String, val reason: String, val groupId: String? = null) : TunnelState
    data class Blocking(val reason: String) : TunnelState        // kill switch engaged, no tunnel
    data class Error(val profileId: String?, val reason: String) : TunnelState
}

/** The tunnel is up, coming up or holding traffic: the user's "on". */
val TunnelState.isActive: Boolean
    get() = this !is TunnelState.Disconnected && this !is TunnelState.Error

/** The group the session runs, if any. */
val TunnelState.groupId: String?
    get() = when (this) {
        is TunnelState.Connecting -> groupId
        is TunnelState.Connected -> groupId
        is TunnelState.FailingOver -> groupId
        else -> null
    }

/** What the session runs (its group, else its profile), to restart exactly that; null without one. */
val TunnelState.target: ConnectTarget?
    get() = groupId?.let(ConnectTarget::Group) ?: when (this) {
        is TunnelState.Connecting -> profileId
        is TunnelState.Connected -> profileId
        is TunnelState.FailingOver -> toProfileId
        else -> null
    }?.takeIf { it.isNotEmpty() }?.let(ConnectTarget::Single)
