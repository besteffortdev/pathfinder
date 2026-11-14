package com.example.pathfinder_vpn.tunnel.netbird

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.tunnel.api.DeviceSignIn
import com.example.pathfinder_vpn.tunnel.api.EngineFiles
import com.example.pathfinder_vpn.tunnel.api.ProtocolKey
import com.example.pathfinder_vpn.tunnel.golib.GoLibrary
import com.example.pathfinder_vpn.tunnel.golib.android.Auth
import com.example.pathfinder_vpn.tunnel.golib.android.Client
import com.example.pathfinder_vpn.tunnel.golib.android.DNSList
import com.example.pathfinder_vpn.tunnel.golib.android.EnvList
import com.example.pathfinder_vpn.tunnel.golib.android.IFaceDiscover
import com.example.pathfinder_vpn.tunnel.golib.android.NetworkChangeListener
import com.example.pathfinder_vpn.tunnel.golib.android.PlatformFiles
import com.example.pathfinder_vpn.tunnel.golib.android.TunAdapter
import com.example.pathfinder_vpn.tunnel.golib.android.URLOpener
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
import kotlinx.coroutines.withContext

/**
 * The wizard's "Sign in": NetBird's own run, which registers the device under its name (the
 * plain Auth login would register it as "android", and the server keeps that name), stopped
 * as soon as the login succeeds, before it ever asks for a tun.
 */
internal class NetbirdSignIn @Inject constructor(@ApplicationContext private val context: Context) : DeviceSignIn {
    override suspend fun signIn(managementUrl: String, deviceName: String, openUrl: (String) -> Unit): String {
        withContext(Dispatchers.IO) {
            GoLibrary.load()
            GoLibrary.bind(context)
        }
        val token = UUID.randomUUID().toString()
        val dir = EngineFiles.pendingDir(context, ENGINE, token).apply { mkdirs() }
        val configFile = File(dir, "config.json")
        val done = CompletableDeferred<Unit>()
        try {
            withContext(Dispatchers.IO) {
                try {
                    Auth(configFile.path, managementUrl, null) // new config: this URL and a new key
                } catch (e: Exception) {
                    throw IOException("NetBird: ${e.message ?: "invalid management URL"}", e)
                }
            }
            val files = object : PlatformFiles {
                override fun configurationFilePath() = configFile.path
                override fun stateFilePath() = File(dir, "state.json").path
                override fun cacheDir() = File(dir, "cache").apply { mkdirs() }.path
            }
            // Asking for a tun means the login went through; the run itself ends here.
            val noTun = object : TunAdapter {
                override fun configureInterface(address: String, addressV6: String, mtu: Long, dns: String, searchDomains: String, routes: String): Long {
                    done.complete(Unit)
                    throw IOException("Signed in")
                }
                override fun protectSocket(fd: Int) = true
                override fun updateAddr(address: String) = Unit
            }
            val ignore = object : NetworkChangeListener {
                override fun onNetworkChanged(p0: String) = Unit
                override fun setInterfaceIP(p0: String) = Unit
                override fun setInterfaceIPv6(p0: String) = Unit
            }
            val opener = object : URLOpener {
                override fun open(url: String, userCode: String) = openUrl(url)
                override fun onLoginSuccess() {
                    done.complete(Unit)
                }
            }
            val name = deviceName.trim().ifEmpty { phoneName(context) }
            val client = Client(Build.VERSION.SDK_INT.toLong(), name, UI_VERSION, noTun, object : IFaceDiscover {
                override fun iFaces() = ""
            }, ignore)
            val thread = Thread({
                val failure = try {
                    client.run(files, opener, false, DNSList(), { }, EnvList())
                    null
                } catch (e: Exception) {
                    e.message
                }
                done.completeExceptionally(IOException(failure?.let { "NetBird sign-in failed: $it" } ?: "NetBird stopped"))
            }, "netbird-signin")
            thread.start()
            try {
                done.await()
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    client.stop()
                    thread.join(STOP_WAIT_MS)
                }
            }
            Log.i(TAG, "Signed in as $name")
            return token
        } catch (e: Throwable) {
            EngineFiles.discard(context, ENGINE, token)
            throw e
        }
    }

    private companion object {
        const val TAG = "NetBird"
        const val STOP_WAIT_MS = 5_000L
    }
}

internal const val ENGINE = "netbird"
internal const val UI_VERSION = "Pathfinder VPN"

/** The name the user gave the phone (Settings → About), else its model. */
internal fun phoneName(context: Context): String =
    Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL

@Module
@InstallIn(SingletonComponent::class)
internal abstract class NetbirdSignInModule {
    @Binds
    @IntoMap
    @ProtocolKey(Protocol.NETBIRD)
    abstract fun signIn(impl: NetbirdSignIn): DeviceSignIn
}
