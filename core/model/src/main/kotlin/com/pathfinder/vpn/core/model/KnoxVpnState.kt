package com.pathfinder.vpn.core.model

/** IKnoxVpnService.getState values. */
enum class KnoxVpnState(val code: Int) { IDLE(1), CONNECTING(2), DISCONNECTING(3), CONNECTED(4), FAILED(5), DELETED(6) }

/** What Knox sees for [profileId]; [sessionProfileId] is the profile the running session was started for, if any. */
fun knoxVpnState(state: TunnelState, profileId: String, exists: Boolean, sessionProfileId: String?): KnoxVpnState {
    val ours = sessionProfileId == profileId
    return when {
        !exists -> KnoxVpnState.DELETED
        state is TunnelState.Connected && state.profileId == profileId -> KnoxVpnState.CONNECTED
        state is TunnelState.Connecting && state.profileId == profileId -> KnoxVpnState.CONNECTING
        state is TunnelState.FailingOver && state.toProfileId == profileId -> KnoxVpnState.CONNECTING
        // The kill switch holds traffic while the session retries.
        state is TunnelState.Blocking && ours -> KnoxVpnState.CONNECTING
        state is TunnelState.Error && (state.profileId == profileId || (state.profileId == null && ours)) -> KnoxVpnState.FAILED
        else -> KnoxVpnState.IDLE
    }
}
