package com.example.pathfinder_vpn.tunnel.openconnect

import org.infradead.libopenconnect.LibOpenConnect

/** Web sign-in (SSO) entry points added to OpenConnect's binding (src/main/cpp/jni_sso.c). */
internal object SsoBridge {
    /** From now on OpenConnect calls the client's onOpenWebview(uri, external) for SSO logins. */
    @JvmStatic external fun enable(lib: LibOpenConnect)

    /**
     * A page of the sign-in loaded; [cookies] and [headers] are flat name, value lists. 0 when
     * OpenConnect has its token, [EAGAIN] to keep going, another negative errno on failure.
     */
    @JvmStatic external fun loadChanged(lib: LibOpenConnect, uri: String?, cookies: Array<String>, headers: Array<String>): Int

    const val EAGAIN = -11
    const val ECANCELED = -125
}
