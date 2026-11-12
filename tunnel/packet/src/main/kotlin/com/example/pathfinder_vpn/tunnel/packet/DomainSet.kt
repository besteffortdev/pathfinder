package com.example.pathfinder_vpn.tunnel.packet

import com.example.pathfinder_vpn.core.model.Domains

/**
 * Domains as sorted 64-bit FNV-1a hashes: 8 bytes per entry, a binary search per label. A million
 * entries make 8 MB and a collision is far less likely than a list's own mistakes. Every entry
 * also covers its subdomains, as DNS blockers usually do.
 */
class DomainSet private constructor(private val hashes: LongArray) {
    val size: Int get() = hashes.size

    /** [name] (lowercase, no final dot) or one of its parents is in the set. */
    fun covers(name: String): Boolean {
        if (hashes.isEmpty()) return false
        var start = 0
        while (true) {
            if (java.util.Arrays.binarySearch(hashes, hash(name, start)) >= 0) return true
            val dot = name.indexOf('.', start)
            if (dot < 0) return false
            start = dot + 1
        }
    }

    fun toArray(): LongArray = hashes.copyOf()

    companion object {
        val EMPTY = DomainSet(LongArray(0))

        fun of(names: Iterable<String>): DomainSet {
            val builder = Builder()
            names.forEach { builder.add(Domains.normalize(it)) }
            return builder.build()
        }

        /** From [toArray]'s output, e.g. read back from disk; sorts and drops duplicates if needed. */
        fun fromHashes(hashes: LongArray): DomainSet = DomainSet(sortedUnique(hashes, hashes.size))

        fun hash(name: String, start: Int = 0): Long {
            var h = -0x340d631b7bdddcdbL // FNV offset basis
            for (i in start until name.length) {
                h = h xor name[i].lowercaseChar().code.toLong()
                h *= 0x100000001b3L
            }
            return h
        }

        private fun sortedUnique(values: LongArray, count: Int): LongArray {
            val sorted = values.copyOf(count)
            sorted.sort()
            var n = 0
            for (i in sorted.indices) if (n == 0 || sorted[n - 1] != sorted[i]) sorted[n++] = sorted[i]
            return if (n == sorted.size) sorted else sorted.copyOf(n)
        }
    }

    class Builder {
        private var values = LongArray(1024)
        private var count = 0

        val size get() = count

        fun add(name: String) {
            if (count == values.size) values = values.copyOf(values.size * 2)
            values[count++] = hash(name)
        }

        fun addAll(other: DomainSet) = other.hashes.forEach { if (count == values.size) values = values.copyOf(values.size * 2); values[count++] = it }

        fun build() = DomainSet(sortedUnique(values, count))
    }
}

/**
 * Hosts files ("0.0.0.0 ads.example.com"), plain domain lists and the domain rules of AdBlock-style
 * lists ("||ads.example.com^"). Exceptions, cosmetic rules and rules with options other than
 * $important are skipped: they need a browser, not DNS.
 */
object BlocklistParser {
    private val LOCAL_NAMES = setOf("localhost", "localhost.localdomain", "local", "broadcasthost", "ip6-localhost", "ip6-loopback")

    /** Calls [add] for every domain of one line. */
    fun parseLine(raw: String, add: (String) -> Unit) {
        val line = raw.trim()
        if (line.isEmpty() || line[0] == '#' || line[0] == '!' || line[0] == '[' || line.startsWith("@@")) return
        if (line.startsWith("||")) {
            val caret = line.indexOf('^')
            if (caret < 0) return
            val rest = line.substring(caret + 1)
            if (rest.isNotEmpty() && rest != "\$important") return
            domain(line.substring(2, caret))?.let(add)
            return
        }
        val tokens = line.substringBefore('#').split(' ', '\t').filter { it.isNotEmpty() }
        when {
            tokens.isEmpty() -> return
            isAddress(tokens[0]) -> tokens.drop(1).forEach { token -> domain(token)?.let(add) }
            tokens.size == 1 -> domain(tokens[0])?.let(add)
        }
    }

    private fun domain(text: String): String? {
        val name = Domains.normalize(text.removePrefix("*."))
        return name.takeIf { '.' in it && it !in LOCAL_NAMES && Domains.isName(it) }
    }

    private fun isAddress(token: String) = token.isNotEmpty() && (token[0].isDigit() || token[0] == ':') && token.all { it.isDigit() || it == '.' || it == ':' || it in 'a'..'f' }
}
