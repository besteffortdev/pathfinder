package com.example.pathfinder_vpn.tunnel.packet

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DomainSetTest {
    @Test
    fun `entries cover their subdomains only`() {
        val set = DomainSet.of(listOf("Ads.Example.com.", "tracker.net"))
        assertTrue(set.covers("ads.example.com"))
        assertTrue(set.covers("x.y.ads.example.com"))
        assertFalse(set.covers("example.com"))
        assertFalse(set.covers("badads.example.com"))
        assertTrue(set.covers("tracker.net"))
        assertEquals(set.size, DomainSet.fromHashes(set.toArray()).size)
    }

    @Test
    fun `reads hosts files, domain lists and AdBlock domain rules`() {
        val text = """
            # comment
            127.0.0.1 localhost
            0.0.0.0 ads.example.com tracker.example.com # inline
            ::1 ip6-localhost
            plain.example.org
            ||adblock.example.net^
            ||important.example.net^${'$'}important
            ||thirdparty.example.net^${'$'}third-party
            @@||allowed.example.net^
            ! adblock comment
            ##.banner
            singlelabel
        """.trimIndent()
        val found = mutableListOf<String>()
        text.lines().forEach { BlocklistParser.parseLine(it, found::add) }
        assertEquals(
            listOf("ads.example.com", "tracker.example.com", "plain.example.org", "adblock.example.net", "important.example.net"),
            found,
        )
    }
}
