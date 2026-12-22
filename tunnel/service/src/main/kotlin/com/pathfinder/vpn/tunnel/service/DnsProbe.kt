package com.pathfinder.vpn.tunnel.service

import com.pathfinder.vpn.tunnel.packet.ROOT_QUERY
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Asks a DNS server inside the tunnel for the root's name servers, so a quiet connection gets
 * traffic back; the packet pipeline sees the answer, whatever it says. The socket stays open and
 * connected between queries: the firewall looks its owner up. Blocking; run [send] off the main thread.
 */
internal class DnsProbe(private val server: InetAddress) : Closeable {
    private var socket: DatagramSocket? = null // guarded by this
    private var closed = false                 // guarded by this

    @Synchronized
    fun send() {
        if (closed) return
        try {
            val out = socket ?: DatagramSocket().also { socket = it; it.connect(server, DNS_PORT) }
            out.send(DatagramPacket(ROOT_QUERY, ROOT_QUERY.size))
        } catch (_: IOException) {
            // Unreachable or refused: only a real inbound packet can pass the check.
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        socket?.close()
    }

    private companion object {
        const val DNS_PORT = 53
    }
}
