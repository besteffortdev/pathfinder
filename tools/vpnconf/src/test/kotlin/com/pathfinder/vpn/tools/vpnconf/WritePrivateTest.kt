package com.pathfinder.vpn.tools.vpnconf

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WritePrivateTest {
    @Test
    fun `new and existing files are written, for the owner only where the system knows that`(@TempDir dir: Path) {
        val fresh = dir.resolve("new.pem")
        val existing = Files.writeString(dir.resolve("old.json"), "older and longer")
        for (path in listOf(fresh, existing)) {
            writePrivate(path.toFile(), "key")
            assertEquals("key", Files.readString(path))
            if ("posix" in path.fileSystem.supportedFileAttributeViews()) {
                assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(path)))
            }
        }
    }
}
