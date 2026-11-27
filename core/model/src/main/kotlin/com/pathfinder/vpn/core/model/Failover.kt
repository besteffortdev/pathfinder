package com.pathfinder.vpn.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

data class FailoverGroup(
    val id: String,
    val name: String,
    val profileIds: List<String>,           // ordered, first = highest priority
    val policy: FailoverPolicy,
    val source: ProfileSource,
    val locked: Boolean,
)

@Serializable
data class FailoverPolicy(
    val connectTimeoutSec: Int = 15,
    val healthCheck: HealthCheck = HealthCheck.Handshake,
    val retriesPerProfile: Int = 1,
    val onRuntimeFailure: RuntimeFailureAction = RuntimeFailureAction.NEXT,
    val failBack: Boolean = false,
    val failBackIntervalSec: Int = 300,
    val loop: Boolean = true,
    /** While connected: seconds between health checks. */
    val checkIntervalSec: Int = 30,
    /** While connected: failed checks in a row that count as a lost connection. */
    val failuresBeforeLost: Int = 2,
    /** Which member to try first: the list order, or the server that answers fastest. */
    val order: MemberOrder = MemberOrder.PRIORITY,
)

@Serializable
sealed interface HealthCheck {
    @Serializable @SerialName("handshake") data object Handshake : HealthCheck
    @Serializable @SerialName("http") data class HttpProbe(val url: String, val expectStatus: Int = 204) : HealthCheck
    @Serializable @SerialName("dns") data class DnsProbe(val hostname: String) : HealthCheck
    /** ICMP echo through the tunnel; [host] is an address or a name. */
    @Serializable @SerialName("ping") data class Ping(val host: String) : HealthCheck
}

enum class RuntimeFailureAction { NEXT, RETRY_SAME, STOP }

/** Member order; [FASTEST] times each server from outside the tunnel before each round, and while connected with fail-back. */
@Serializable
enum class MemberOrder { PRIORITY, FASTEST }
