package com.pathfinder.vpn.tunnel.openconnect

import org.infradead.libopenconnect.LibOpenConnect

/** Web sign-in (SSO) entry points added to OpenConnect's binding (src/main/cpp/jni_sso.c). */
internal object SsoBridge {
    /** From now on OpenConnect calls the client's onOpenWebview(uri, external) for SSO logins. */
    @JvmStatic external fun enable(lib: LibOpenConnect)

    /** A sign-in page loaded ([cookies], [headers] as flat name, value lists): 0 = token, [EAGAIN] = go on, else a -errno. */
    @JvmStatic external fun loadChanged(lib: LibOpenConnect, uri: String?, cookies: Array<String>, headers: Array<String>): Int

    const val EAGAIN = -11
    const val ECANCELED = -125
}
