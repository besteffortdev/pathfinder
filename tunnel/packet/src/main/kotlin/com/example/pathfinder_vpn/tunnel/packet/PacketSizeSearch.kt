package com.example.pathfinder_vpn.tunnel.packet

/** The search, apart from the sockets. */
object PacketSizeSearch {
    /** Below these the limit is not lowered further: the minimum every IPv4 / IPv6 link carries. */
    const val FLOOR_V4 = 576
    const val FLOOR_V6 = 1280
    /** Close enough: the search stops when the gap is this small. */
    const val STEP = 8

    /**
     * The largest packet size up to [top] that [answers] (size, tries) gets a reply for: [top] when
     * it gets through, [floor] when even that is lost. Null when a [small] packet gets no answer
     * (the host doesn't answer pings, or the tunnel isn't passing traffic), so nothing is known.
     */
    fun find(top: Int, floor: Int, small: Int, answers: (size: Int, tries: Int) -> Boolean): Int? {
        if (!answers(small, 3)) return null
        if (top <= floor || answers(top, 2)) return top
        // Lost: is it the size, or did the tunnel just stop answering?
        if (!answers(small, 2)) return null
        if (!answers(floor, 2)) return floor
        var good = floor
        var bad = top
        while (bad - good > STEP) {
            val middle = (good + bad) / 2 and 1.inv()
            if (answers(middle, 2)) good = middle else bad = middle
        }
        return good
    }
}
