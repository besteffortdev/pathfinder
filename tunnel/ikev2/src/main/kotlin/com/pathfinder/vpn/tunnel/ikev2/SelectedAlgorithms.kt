package com.pathfinder.vpn.tunnel.ikev2

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Inspect at most the last 64 KiB of the current charon session, on demand. */
internal fun selectedAlgorithms(log: File): List<String> = try {
    RandomAccessFile(log, "r").use { file ->
        val length = file.length()
        val bytes = ByteArray(minOf(length, 65_536L).toInt())
        file.seek(length - bytes.size)
        file.readFully(bytes)
        parseSelectedAlgorithms(bytes.decodeToString().lineSequence())
    }
} catch (_: IOException) {
    emptyList()
}

internal fun parseSelectedAlgorithms(lines: Sequence<String>): List<String> {
    val result = mutableMapOf<String, String>()
    for (line in lines) {
        val choice = line.substringAfter("selected proposal: ", "").trim()
        if (PROPOSAL.matches(choice)) result[choice.substringBefore(':')] = choice
    }
    return listOfNotNull(result["IKE"], result["ESP"])
}

private val PROPOSAL = Regex("(IKE|ESP):(AES|CHACHA20|CAMELLIA|3DES|NULL)[A-Z0-9_+/-]{1,180}")
