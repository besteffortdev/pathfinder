package com.example.pathfinder_vpn.tunnel.zerotier

import com.example.pathfinder_vpn.tunnel.zerotier.ZerotierNative.StateType
import java.io.File

/**
 * The core's state objects as files in a profile's folder (EngineFiles: noBackupFilesDir, never
 * backed up), with the names ZeroTier's own service uses. The identity's secret half stays on
 * the device. A profile's custom planet always wins over a stored one.
 */
internal class ZerotierState(private val dir: File, private val customPlanet: ByteArray?) {
    fun get(type: Int, id0: Long): ByteArray? {
        if (type == StateType.PLANET && customPlanet != null) return customPlanet
        return file(type, id0)?.takeIf { it.isFile }?.readBytes()
    }

    fun put(type: Int, id0: Long, data: ByteArray?) {
        if (type == StateType.PLANET && customPlanet != null) return
        val file = file(type, id0) ?: return
        if (data == null) {
            file.delete()
            return
        }
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeBytes(data)
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
    }

    /** The device's ZeroTier address once it has an identity ("1a2b3c4d5e"), or null. */
    fun address(): String? = publicIdentity(dir)

    private fun file(type: Int, id0: Long): File? = when (type) {
        StateType.IDENTITY_PUBLIC -> File(dir, "identity.public")
        StateType.IDENTITY_SECRET -> File(dir, "identity.secret")
        StateType.PLANET -> File(dir, "planet")
        StateType.MOON -> File(dir, "moons.d/%016x.moon".format(id0))
        StateType.PEER -> File(dir, "peers.d/%010x.peer".format(id0))
        StateType.NETWORK_CONFIG -> File(dir, "networks.d/%016x.conf".format(id0))
        else -> null
    }

    companion object {
        /** The address in [dir]'s identity.public ("<address>:0:<keys>"), or null. */
        fun publicIdentity(dir: File): String? =
            File(dir, "identity.public").takeIf { it.isFile }?.readText()?.substringBefore(':')?.trim()
                ?.takeIf { it.length == 10 && it.all { c -> c.isDigit() || c in 'a'..'f' } }
    }
}
