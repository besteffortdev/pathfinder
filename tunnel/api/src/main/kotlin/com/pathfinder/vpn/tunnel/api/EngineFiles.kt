package com.pathfinder.vpn.tunnel.api

import android.content.Context
import java.io.File
import java.io.IOException

/**
 * Per-profile state an engine keeps between connections (a mesh VPN's device identity, what an
 * IKEv2 server negotiated), in
 * `noBackupFilesDir/<engine>/<profileId>`: never backed up, removed with the profile. An identity
 * made before its profile exists (the wizard's sign-in) waits under a token in [PENDING].
 */
object EngineFiles {
    /** Engines that keep such state; the folder names under noBackupFilesDir. */
    private val ENGINES = listOf("netbird", "tailscale", "zerotier", "ikev2")

    /** '~' is not allowed in profile ids, so this never clashes with one. */
    private const val PENDING = "~pending"
    private const val PENDING_MAX_AGE_MS = 24 * 60 * 60 * 1000L

    fun dir(context: Context, engine: String, profileId: String): File = child(root(context, engine), profileId)

    /** A new identity that has no profile yet. */
    fun pendingDir(context: Context, engine: String, token: String): File = child(File(root(context, engine), PENDING), token)

    /** Gives a pending identity to [profileId], replacing any it had. */
    fun adopt(context: Context, engine: String, token: String, profileId: String) {
        val from = pendingDir(context, engine, token)
        val to = dir(context, engine, profileId)
        if (!from.isDirectory) throw IOException("The sign-in has expired: sign in again")
        to.deleteRecursively()
        if (!from.renameTo(to)) throw IOException("Could not keep the sign-in")
    }

    fun discard(context: Context, engine: String, token: String) {
        pendingDir(context, engine, token).deleteRecursively()
    }

    /** Forgets this profile's identity: the next connection registers the device again. */
    fun forget(context: Context, profileId: String) {
        if (!safe(profileId)) return // stored before ids were checked: nothing of ours is under that name
        ENGINES.forEach { child(root(context, it), profileId).deleteRecursively() }
    }

    /** The file [name] of every profile and pending identity of [engine] that has one. */
    fun saved(context: Context, engine: String, name: String): List<File> {
        val root = root(context, engine)
        val dirs = root.listFiles().orEmpty().filter { it.name != PENDING } + File(root, PENDING).listFiles().orEmpty()
        return dirs.map { File(it, name) }.filter { it.isFile }
    }

    /** Removes the state of profiles that no longer exist, and pending identities nobody saved. */
    fun prune(context: Context, profileIds: Set<String>, now: Long = System.currentTimeMillis()) {
        ENGINES.forEach { engine ->
            root(context, engine).listFiles()?.forEach { entry ->
                if (entry.name == PENDING) {
                    entry.listFiles()?.filter { now - it.lastModified() > PENDING_MAX_AGE_MS }?.forEach { it.deleteRecursively() }
                } else if (entry.name !in profileIds) {
                    entry.deleteRecursively()
                }
            }
        }
    }

    private fun root(context: Context, engine: String): File {
        require(engine in ENGINES) { "Unknown engine folder $engine" }
        return File(context.noBackupFilesDir, engine)
    }

    /** [name] inside [parent]; refuses a name that would leave it (a profile id from a file could be ".."). */
    private fun child(parent: File, name: String): File {
        require(safe(name)) { "Unsafe folder name $name" }
        return File(parent, name)
    }

    private fun safe(name: String) = SAFE_NAME.matches(name) && name.any { it != '.' }

    private val SAFE_NAME = Regex("[A-Za-z0-9._-]{1,64}")
}

/** Joins a mesh VPN with the browser sign-in before its profile exists (the wizard); bound with `@IntoMap @ProtocolKey`. */
interface DeviceSignIn {
    /** Signs a device in to [managementUrl] as [deviceName], pages through [openUrl]; returns the pending identity's token. */
    suspend fun signIn(managementUrl: String, deviceName: String, openUrl: (String) -> Unit): String
}

/** A mesh device's address, which the network's admin authorizes (ZeroTier); bound with `@IntoMap @ProtocolKey`. */
interface DeviceIdentity {
    /** [profileId]'s device address, its identity created now if it has none yet. */
    suspend fun deviceId(profileId: String): String
}
