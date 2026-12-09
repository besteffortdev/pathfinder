package com.pathfinder.vpn.core.model

import java.time.Instant

/** One line of the connection history: when the VPN connected, failed over or dropped, and why. */
data class ConnectionEvent(
    val at: Instant,
    val kind: Kind,
    /** The profile it is about, by name at the time (profiles can be renamed or deleted later). */
    val profileName: String? = null,
    /** The group or target a session started for. */
    val target: String? = null,
    /** The reason, error message or rule. */
    val detail: String? = null,
    val id: Long = 0,
) {
    enum class Kind {
        /** A session began: [target], and [detail] says what started it when known. */
        STARTED,
        CONNECTED,
        ATTEMPT_FAILED,
        HEALTH_CHECK_FAILED,
        /** A connected tunnel stopped working. */
        LOST,
        /** A lower-priority profile tries the group's first ones again. */
        FAIL_BACK,
        /** A "fastest server first" group timed its members: [detail] lists them. */
        RESPONSE_TIMES,
        /** A clearly faster member was found while connected: [profileName] is tried first. */
        FASTER,
        WAITING_FOR_NETWORK,
        /** Every attempt failed: the session ended. */
        GAVE_UP,
        /** Every attempt failed and the kill switch keeps traffic blocked. */
        BLOCKED,
        DISCONNECTED,
        /** A WebSocket relay started or ended for [profileName] (app/websocket-chaining-plan.md). */
        RELAY,
        /** The packet size check found a limit for [profileName] (or found it gone). */
        PACKET_SIZE,

        /** A network rule acted (untrusted or trusted Wi-Fi). */
        RULE,

        /** Always reconnect: the attempts failed ([detail]) and the target is tried again shortly. */
        RETRYING,
    }

    val failure: Boolean
        get() = kind in setOf(Kind.ATTEMPT_FAILED, Kind.HEALTH_CHECK_FAILED, Kind.LOST, Kind.GAVE_UP, Kind.BLOCKED, Kind.RETRYING)

    fun describe(): String = when (kind) {
        Kind.STARTED -> "Connecting to ${target ?: "the default connection"}" + (detail?.let { " ($it)" } ?: "")
        Kind.CONNECTED -> "Connected to $profileName" + (target?.let { " in $it" } ?: "")
        Kind.ATTEMPT_FAILED -> "$profileName failed: $detail"
        Kind.HEALTH_CHECK_FAILED -> "$profileName: $detail"
        Kind.LOST -> "Lost $profileName: $detail"
        Kind.FAIL_BACK -> "Trying ${target ?: "the first profiles"} again (fail-back)"
        Kind.RESPONSE_TIMES -> "Response times: ${detail.orEmpty()}"
        Kind.FASTER -> "Switching to $profileName, which answers faster" + (detail?.let { " ($it)" } ?: "")
        Kind.WAITING_FOR_NETWORK -> "Waiting for a network"
        Kind.GAVE_UP -> "Stopped: $detail"
        Kind.BLOCKED -> "Traffic blocked after every attempt failed: $detail"
        Kind.DISCONNECTED -> "Disconnected" + (detail?.let { ": $it" } ?: "")
        Kind.RELAY -> "$profileName: ${detail.orEmpty()}"
        Kind.PACKET_SIZE -> "$profileName: ${detail.orEmpty()}"
        Kind.RULE -> detail.orEmpty()
        Kind.RETRYING -> "Trying again (always reconnect): $detail"
    }
}
