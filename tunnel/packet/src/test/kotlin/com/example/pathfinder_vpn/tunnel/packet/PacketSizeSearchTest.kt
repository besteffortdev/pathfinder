package com.example.pathfinder_vpn.tunnel.packet

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PacketSizeSearchTest {
    /** A path that carries packets up to [limit] bytes. */
    private class Path(val limit: Int, var alive: Boolean = true) {
        val sent = mutableListOf<Int>()
        fun answers(size: Int, tries: Int): Boolean {
            sent += size
            return alive && size <= limit
        }
    }

    @Test
    fun `a path that carries the full size costs two pings`() {
        val path = Path(1500)
        assertEquals(1400, PacketSizeSearch.find(1400, 576, 84, path::answers))
        assertEquals(listOf(84, 1400), path.sent)
    }

    @Test
    fun `a black hole is found within the step`() {
        val path = Path(1332)
        val found = PacketSizeSearch.find(1400, 576, 84, path::answers)!!
        assertTrue(found in 1332 - PacketSizeSearch.STEP..1332, "found $found")
        assertTrue(path.sent.size <= 14, "sent ${path.sent.size}")
    }

    @Test
    fun `no answer to a small ping means nothing is known`() {
        assertNull(PacketSizeSearch.find(1400, 576, 84, Path(1500, alive = false)::answers))
    }

    @Test
    fun `a tunnel that stops answering during the check is not read as a limit`() {
        val path = Path(1500)
        val answers = { size: Int, tries: Int -> path.answers(size, tries).also { if (size == 1400) path.alive = false } && size != 1400 }
        assertNull(PacketSizeSearch.find(1400, 576, 84, answers))
    }

    @Test
    fun `below the floor the floor is kept`() {
        assertEquals(1280, PacketSizeSearch.find(1400, 1280, 104, Path(1000)::answers))
    }
}
