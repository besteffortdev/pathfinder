package com.pathfinder.vpn.tunnel.packet

/** The one question of a standard DNS query. [end] is where the question section ends. */
internal class DnsQuestion(val id: Int, val name: String, val type: Int, val end: Int)

/** A query for the root's name servers: every resolver answers something, no name leaks and no blocklist matches. */
val ROOT_QUERY: ByteArray = byteArrayOf(0x50, 0x46, 0x01, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 1)

internal object Dns {
    const val TYPE_A = 1
    const val TYPE_CNAME = 5
    const val TYPE_AAAA = 28
    const val RCODE_SERVFAIL = 2
    const val RCODE_NXDOMAIN = 3

    /** Blocked names answer this long, so unblocking takes effect soon. */
    private const val BLOCKED_TTL = 60

    /** A standard query with exactly one question, or null for anything else. */
    fun question(b: ByteArray, offset: Int, length: Int): DnsQuestion? {
        if (length < 17) return null
        val flags = u16(b, offset + 2)
        if (flags and 0x8000 != 0 || (flags ushr 11) and 0xF != 0) return null // a response, or not QUERY
        if (u16(b, offset + 4) != 1) return null
        val (name, next) = readName(b, offset, offset + 12, offset + length) ?: return null
        if (next + 4 > offset + length || name.isEmpty()) return null
        return DnsQuestion(u16(b, offset), name, u16(b, next), next + 4 - offset)
    }

    /** The answer to a blocked query: 0.0.0.0 for A, :: for AAAA, NODATA otherwise, so the app fails fast. */
    fun blockedAnswer(b: ByteArray, offset: Int, q: DnsQuestion): ByteArray {
        val rdata = when (q.type) {
            TYPE_A -> 4
            TYPE_AAAA -> 16
            else -> -1
        }
        val answer = if (rdata < 0) 0 else 12 + rdata
        val out = ByteArray(q.end + answer)
        b.copyInto(out, 0, offset, offset + q.end)
        val rd = out[2].toInt() and 0x01
        out[2] = (0x80 or rd).toByte() // QR, opcode 0, RD as asked
        out[3] = 0x80.toByte()         // RA, NOERROR
        put16(out, 6, if (rdata < 0) 0 else 1)
        put16(out, 8, 0)
        put16(out, 10, 0)
        if (rdata >= 0) {
            var at = q.end
            put16(out, at, 0xC00C); at += 2 // name: pointer to the question
            put16(out, at, q.type); at += 2
            put16(out, at, 1); at += 2      // IN
            put16(out, at, 0); put16(out, at + 2, BLOCKED_TTL); at += 4
            put16(out, at, rdata)           // rdata stays zero: 0.0.0.0 or ::
        }
        return out
    }

    /** A header-only error answer, e.g. SERVFAIL when the DoH server cannot be reached. */
    fun errorAnswer(b: ByteArray, offset: Int, q: DnsQuestion, rcode: Int): ByteArray {
        val out = ByteArray(q.end)
        b.copyInto(out, 0, offset, offset + q.end)
        out[2] = (0x80 or (out[2].toInt() and 0x01)).toByte()
        out[3] = (0x80 or rcode).toByte()
        put16(out, 6, 0); put16(out, 8, 0); put16(out, 10, 0)
        return out
    }

    /** Gives [sink] each address of a response with the names that led to it (question and CNAMEs), for host name rules. */
    fun answers(b: ByteArray, offset: Int, length: Int, sink: (address: ByteArray, names: Set<String>, ttl: Int) -> Unit) {
        val end = offset + length
        if (length < 12) return
        val flags = u16(b, offset + 2)
        if (flags and 0x8000 == 0 || flags and 0xF != 0) return
        val questions = u16(b, offset + 4)
        val count = u16(b, offset + 6)
        var at = offset + 12
        val names = LinkedHashSet<String>()
        repeat(questions) {
            val (name, next) = readName(b, offset, at, end) ?: return
            names += name
            at = next + 4
        }
        val addresses = ArrayList<Pair<ByteArray, Int>>()
        repeat(count) {
            val (owner, next) = readName(b, offset, at, end) ?: return
            if (next + 10 > end) return
            val type = u16(b, next)
            val ttl = (u16(b, next + 4) shl 16) or u16(b, next + 6)
            val size = u16(b, next + 8)
            val data = next + 10
            if (data + size > end) return
            when {
                type == TYPE_A && size == 4 || type == TYPE_AAAA && size == 16 -> {
                    names += owner
                    addresses += b.copyOfRange(data, data + size) to ttl
                }
                type == TYPE_CNAME -> {
                    names += owner
                    readName(b, offset, data, end)?.let { names += it.first }
                }
            }
            at = data + size
        }
        addresses.forEach { (address, ttl) -> sink(address, names, ttl) }
    }

    /** A (possibly compressed) name, lowercase without the final dot, and where the record goes on. */
    fun readName(b: ByteArray, base: Int, start: Int, end: Int): Pair<String, Int>? {
        val name = StringBuilder()
        var at = start
        var next = -1
        var jumps = 0
        while (true) {
            if (at >= end) return null
            val len = b[at].toInt() and 0xFF
            when {
                len == 0 -> { if (next < 0) next = at + 1; break }
                len and 0xC0 == 0xC0 -> {
                    if (at + 1 >= end || ++jumps > 16) return null
                    if (next < 0) next = at + 2
                    at = base + (((len and 0x3F) shl 8) or (b[at + 1].toInt() and 0xFF))
                }
                len and 0xC0 != 0 -> return null
                else -> {
                    if (at + 1 + len > end || name.length + len > 253) return null
                    if (name.isNotEmpty()) name.append('.')
                    for (i in at + 1..at + len) name.append((b[i].toInt() and 0xFF).toChar().lowercaseChar())
                    at += 1 + len
                }
            }
        }
        return name.toString() to next
    }

    private fun u16(b: ByteArray, at: Int) = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
    private fun put16(b: ByteArray, at: Int, value: Int) = PacketBuilder.put16(b, at, value)
}
