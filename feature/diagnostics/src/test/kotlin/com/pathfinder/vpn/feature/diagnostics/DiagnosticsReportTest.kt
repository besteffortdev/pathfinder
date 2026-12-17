package com.pathfinder.vpn.feature.diagnostics

import com.pathfinder.vpn.core.model.ConnectionEvent
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.ZipInputStream
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DiagnosticsReportTest {
    private fun ByteArrayOutputStream.entries() = ZipInputStream(toByteArray().inputStream()).use { zip ->
        buildMap {
            while (true) {
                val entry = zip.nextEntry ?: break
                put(entry.name, zip.readBytes().decodeToString())
            }
        }
    }

    @Test
    fun `default report only writes versions and event times and kinds`() = runTest {
        val event = ConnectionEvent(Instant.EPOCH, ConnectionEvent.Kind.LOST, "Office", "Work", "private details")
        val output = ByteArrayOutputStream()
        writeDiagnostics(output, "versions", listOf(event)) { error("must not collect details") }
        assertEquals(
            mapOf("summary.txt" to "versions", "connection-history.txt" to "1970-01-01T00:00:00Z  LOST"),
            output.entries(),
        )
    }

    @Test
    fun `only the detailed report invokes the optional collector`() = runTest {
        val output = ByteArrayOutputStream()
        writeDiagnostics(output, "versions", emptyList(), detailed = true) { add -> add("summary.txt", "full") }
        assertEquals(mapOf("summary.txt" to "full"), output.entries())
    }

    @Test
    fun `oversized logs are omitted in full`() {
        val log = "a".repeat(10_000)
        assertEquals(log, log.reader().readBoundedLog(log.length))
        assertEquals("Log omitted (size limit)", log.reader().readBoundedLog(log.length - 1))
    }
}
