package com.example.pathfinder_vpn.tunnel.packet

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MssClampTest {
    /** A TCP header with [flags] and the options NOP, NOP, MSS [mss], then window scale. */
    private fun tcp(flags: Int, mss: Int): ByteArray {
        val t = ByteArray(32)
        PacketBuilder.put16(t, 0, 40000)
        PacketBuilder.put16(t, 2, 443)
        t[12] = (8 shl 4).toByte() // 32 bytes
        t[13] = flags.toByte()
        PacketBuilder.put16(t, 14, 65535)
        val options = byteArrayOf(1, 1, 2, 4, (mss ushr 8).toByte(), mss.toByte(), 3, 3, 7, 0, 0, 0)
        options.copyInto(t, 20)
        return t
    }

    private fun withChecksum(packet: ByteArray, v6: Boolean): ByteArray {
        val t = if (v6) 40 else 20
        val length = packet.size - t
        val sum = if (v6) PacketBuilder.add(0, packet, 8, 32) + length + Proto.TCP else PacketBuilder.add(0, packet, 12, 8) + Proto.TCP + length
        PacketBuilder.put16(packet, t + 16, PacketBuilder.fold(PacketBuilder.add(sum, packet, t, length)))
        return packet
    }

    private fun checksumOk(packet: ByteArray, v6: Boolean): Boolean {
        val t = if (v6) 40 else 20
        val length = packet.size - t
        val sum = if (v6) PacketBuilder.add(0, packet, 8, 32) + length + Proto.TCP else PacketBuilder.add(0, packet, 12, 8) + Proto.TCP + length
        return PacketBuilder.fold(PacketBuilder.add(sum, packet, t, length)) == 0
    }

    private fun mssOf(packet: ByteArray, v6: Boolean): Int {
        val at = (if (v6) 40 else 20) + 24
        return ((packet[at].toInt() and 0xFF) shl 8) or (packet[at + 1].toInt() and 0xFF)
    }

    private fun syn4(flags: Int = 0x02, mss: Int = 1460) =
        withChecksum(TestPackets.ip4("10.10.10.2", "93.184.216.34", Proto.TCP, tcp(flags, mss)), v6 = false)

    private fun syn6(mss: Int = 1440) =
        withChecksum(TestPackets.ip6("fd00::2", "2606:4700::1", Proto.TCP, tcp(0x02, mss)), v6 = true)

    @Test
    fun `a SYN gets the MSS for the limit and a valid checksum`() {
        val p = syn4()
        assertTrue(checksumOk(p, v6 = false))
        assertTrue(MssClamp.clamp(p, p.size, 1300))
        assertEquals(1260, mssOf(p, v6 = false))
        assertTrue(checksumOk(p, v6 = false))
    }

    @Test
    fun `a SYN-ACK from the server is clamped too`() {
        val p = syn4(flags = 0x12)
        assertTrue(MssClamp.clamp(p, p.size, 1400))
        assertEquals(1360, mssOf(p, v6 = false))
        assertTrue(checksumOk(p, v6 = false))
    }

    @Test
    fun `IPv6 leaves room for its longer header`() {
        val p = syn6()
        assertTrue(MssClamp.clamp(p, p.size, 1340))
        assertEquals(1280, mssOf(p, v6 = true))
        assertTrue(checksumOk(p, v6 = true))
    }

    @Test
    fun `a smaller MSS and non-SYN packets are left alone`() {
        val small = syn4(mss = 1200)
        val before = small.copyOf()
        assertFalse(MssClamp.clamp(small, small.size, 1300))
        assertArrayEquals(before, small)

        val ack = syn4(flags = 0x10)
        val ackBefore = ack.copyOf()
        assertFalse(MssClamp.clamp(ack, ack.size, 1300))
        assertArrayEquals(ackBefore, ack)

        val udp = TestPackets.ip4("10.10.10.2", "1.1.1.1", Proto.UDP, TestPackets.udp(5000, 53, ByteArray(30)))
        assertFalse(MssClamp.clamp(udp, udp.size, 1300))
    }

    @Test
    fun `truncated options are not read past the header`() {
        val p = syn4()
        p[20 + 12] = (6 shl 4).toByte() // header says 24 bytes: MSS option cut in half
        assertFalse(MssClamp.clamp(p, p.size, 1300))
    }
}
