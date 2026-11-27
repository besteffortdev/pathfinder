/*
 * The VpnService side of strongSwan's libandroidbridge JNI contract, forwarding to Ikev2Engine.
 *
 * establishNoDns: while an IKE_SA is re-established, the previous tun stays with DNS pointed at a
 * sink inside it. Upstream removes the DNS servers instead, which sends every app's queries to the
 * underlying network's resolver (Android does that even in lockdown). The cost: charon cannot
 * re-resolve a gateway given by host name, so such a reauthentication fails and the orchestrator
 * reconnects from scratch behind the kill switch.
 */
package org.strongswan.android.logic

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.annotation.Keep
import java.security.PrivateKey

/**
 * What strongSwan's libandroidbridge calls into. The class and member names and signatures are
 * its JNI contract (upstream this is the app's VpnService). Here it only has to be a Context
 * (the bridge asks for the package name, and creates [Scheduler] and NetworkManager with it)
 * and forwards everything to a [Host].
 */
@Keep
class CharonVpnService(base: Context, private val host: Host) : ContextWrapper(base) {

    interface Host {
        fun status(code: Int)
        fun protect(fd: Int): Boolean
        /** DER-encoded CA certificates the server certificate may chain to. */
        fun trustedCertificates(): List<ByteArray>
        /** DER-encoded chain, the client certificate first; null when the profile has none. */
        fun userCertificate(): List<ByteArray>?
        fun userKey(): PrivateKey?
        /** A detached tun descriptor that charon owns from then on, or -1. */
        fun establish(tun: Tun): Int
    }

    /** What charon negotiated, collected through [BuilderAdapter]. */
    data class Tun(
        val addresses: List<String> = emptyList(),
        val routes: List<String> = emptyList(),
        val dnsServers: List<String> = emptyList(),
        val mtu: Int? = null,
        /** The reauthentication tun: DNS goes to a sink (TunConfig.sinkDns). */
        val sinkDns: Boolean = false,
    )

    external fun initializeCharon(builder: BuilderAdapter, logfile: String, appdir: String, byod: Boolean, ipv6: Boolean): Boolean
    external fun deinitializeCharon()
    /** [config] is a strongswan.conf-style settings string (see Ikev2Config). */
    external fun initiate(config: String)

    // Called by charon's threads: nothing may throw back into native code.

    fun updateStatus(status: Int) {
        runCatching { host.status(status) }
    }

    fun updateImcState(value: Int) = Unit
    fun addRemediationInstruction(instruction: String) = Unit
    fun protect(fd: Int): Boolean = runCatching { host.protect(fd) }.getOrDefault(false)
    fun getTrustedCertificates(): Array<ByteArray>? = runCatching { host.trustedCertificates().toTypedArray() }.getOrNull()
    fun getUserCertificate(): Array<ByteArray>? = runCatching { host.userCertificate()?.toTypedArray() }.getOrNull()
    fun getUserKey(): PrivateKey? = runCatching { host.userKey() }.getOrNull()

    /** Collects the tun settings; [establish] hands them over and starts a new set. */
    @Keep
    class BuilderAdapter(private val host: Host) {
        private var pending = Tun()
        private var established: Tun? = null

        @Synchronized fun addAddress(address: String, prefixLength: Int): Boolean {
            pending = pending.copy(addresses = pending.addresses + "$address/$prefixLength")
            return true
        }

        @Synchronized fun addRoute(address: String, prefixLength: Int): Boolean {
            pending = pending.copy(routes = pending.routes + "$address/$prefixLength")
            return true
        }

        @Synchronized fun addDnsServer(address: String): Boolean {
            pending = pending.copy(dnsServers = pending.dnsServers + address)
            return true
        }

        @Synchronized fun setMtu(mtu: Int): Boolean {
            pending = pending.copy(mtu = mtu)
            return true
        }

        fun establish(): Int {
            val tun = synchronized(this) { pending.also { established = it; pending = Tun() } }
            return runCatching { host.establish(tun) }.getOrDefault(-1)
        }

        /** While an IKE_SA is re-established: the previous tun with DNS pointed at a sink (why and the cost: file header). */
        fun establishNoDns(): Int {
            val tun = synchronized(this) { established } ?: return -1
            return runCatching { host.establish(tun.copy(dnsServers = emptyList(), sinkDns = true)) }.getOrDefault(-1)
        }
    }

    companion object {
        // updateStatus codes (charonservice.h)
        const val STATE_CHILD_STATE_UP = 1
        const val STATE_CHILD_STATE_DOWN = 2
        const val STATE_AUTH_ERROR = 3
        const val STATE_PEER_AUTH_ERROR = 4
        const val STATE_LOOKUP_ERROR = 5
        const val STATE_UNREACHABLE_ERROR = 6
        const val STATE_CERTIFICATE_UNAVAILABLE = 7
        const val STATE_GENERIC_ERROR = 8
        /** Ours (android_service.c): the server accepted none of the IKE or ESP proposals. */
        const val STATE_PROPOSAL_ERROR = 9
        /** Ours too: 1000 + the IANA number of the IKE_SA's key exchange method, before CHILD_STATE_UP. */
        const val STATE_KE_METHOD = 1000

        @JvmStatic fun getAndroidVersion(): String = "Android ${Build.VERSION.RELEASE} - ${Build.DISPLAY}/${Build.VERSION.SECURITY_PATCH}"

        @JvmStatic fun getDeviceString(): String = "${Build.MODEL} - ${Build.BRAND}/${Build.PRODUCT}/${Build.MANUFACTURER}"
    }
}
