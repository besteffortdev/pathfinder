package com.example.pathfinder_vpn.tunnel.packet

import android.content.Context
import android.net.ConnectivityManager
import java.net.InetAddress
import java.net.InetSocketAddress

/** Only the app running the active VPN may ask (API 29+); anything else throws, which counts as unknown. */
class ConnectivityUidResolver(context: Context) : UidResolver {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    override fun uid(protocol: Int, local: ByteArray, localPort: Int, remote: ByteArray, remotePort: Int): Int =
        connectivity.getConnectionOwnerUid(
            protocol,
            InetSocketAddress(InetAddress.getByAddress(local), localPort),
            InetSocketAddress(InetAddress.getByAddress(remote), remotePort),
        )
}
