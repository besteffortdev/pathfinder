package com.example.pathfinder_vpn.tunnel.tailscale

import android.content.Context
import android.util.Log
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.tunnel.api.DeviceSignIn
import com.example.pathfinder_vpn.tunnel.api.EngineFiles
import com.example.pathfinder_vpn.tunnel.api.ProtocolKey
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.NotificationManager
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The wizard's "Sign in": a new login profile in the shared backend, logged in through the
 * browser, then stopped (WantRunning off). Its id waits in a pending EngineFiles folder until the
 * wizard saves the profile; a login nobody saves is deleted by the next connection's prune.
 */
internal class TailscaleSignIn @Inject constructor(
    @ApplicationContext private val context: Context,
    private val backend: TailscaleBackend,
) : DeviceSignIn {
    override suspend fun signIn(managementUrl: String, deviceName: String, openUrl: (String) -> Unit): String {
        if (!backend.lock.tryLock()) throw IOException("A Tailscale connection is running: disconnect it, then sign in")
        try {
            val done = CompletableDeferred<Unit>()
            var watcher: NotificationManager? = null
            try {
                withContext(Dispatchers.IO) {
                    backend.app()
                    backend.api("PUT", "profiles/")
                    // Changes only: the new profile's own states, not what the backend showed before.
                    watcher = backend.watch(TailscaleBackend.NOTIFY_CHANGES) { n ->
                        // Tailscale retries a failed registration itself (e.g. "410: auth path not found"
                        // for a link that expired); the user can still Cancel.
                        n.text("ErrMessage")?.let { Log.w(TailscaleBackend.TAG, "Sign-in: $it") }
                        n.text("BrowseToURL")?.let(openUrl)
                        // Not LoginFinished: it comes before the login profile is saved and has an id.
                        // The state leaves NeedsLogin only after that.
                        when (if (n.present("State")) n.optInt("State") else -1) {
                            IpnState.NEEDS_MACHINE_AUTH, IpnState.STOPPED, IpnState.STARTING, IpnState.RUNNING -> done.complete(Unit)
                        }
                    }
                    backend.login(managementUrl, deviceName.trim(), null)
                }
                done.await()
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { watcher?.stop() }
                    runCatching { backend.editPrefs(JSONObject().put("WantRunning", false).put("WantRunningSet", true)) }
                }
            }
            val id = withContext(Dispatchers.IO) { savedLoginId() }
            if (id.isEmpty()) throw IOException("The Tailscale sign-in did not finish: try again")
            val token = UUID.randomUUID().toString()
            withContext(Dispatchers.IO) {
                val dir = EngineFiles.pendingDir(context, ENGINE, token).apply { mkdirs() }
                File(dir, PROFILE_FILE).writeText(id)
            }
            Log.i(TailscaleBackend.TAG, "Signed in")
            return token
        } finally {
            backend.lock.unlock()
        }
    }

    /** The new login profile's id, which Tailscale assigns as it saves the login. */
    private suspend fun savedLoginId(): String {
        repeat(ID_ATTEMPTS) {
            backend.currentProfileId().takeIf { it.isNotEmpty() }?.let { return it }
            delay(ID_RETRY_MS)
        }
        return ""
    }

    private companion object {
        const val ID_ATTEMPTS = 25
        const val ID_RETRY_MS = 200L
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class TailscaleSignInModule {
    @Binds
    @IntoMap
    @ProtocolKey(Protocol.TAILSCALE)
    abstract fun signIn(impl: TailscaleSignIn): DeviceSignIn
}
