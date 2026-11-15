package com.example.pathfinder_vpn.tunnel.tailscale

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.util.Base64
import android.util.Log
import com.example.pathfinder_vpn.tunnel.golib.GoLibrary
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.AppContext
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.Application
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.Libtailscale
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.NotificationCallback
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.NotificationManager
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.OutputStream as TsOutputStream
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.InputStream as TsInputStream
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.ShareFileHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject

/**
 * Tailscale's backend (libtailscale in libgojni.so), started once per process on first use: it
 * keeps one set of login profiles, so each Pathfinder profile maps to one of them (its id in
 * `EngineFiles.dir/profile`). Driven through the LocalAPI, as Tailscale's own app does.
 * Never uploads logs to Tailscale; Taildrop is refused.
 */
@Singleton
internal class TailscaleBackend @Inject constructor(@ApplicationContext private val context: Context) {
    private val store = TailscaleStateStore(File(context.noBackupFilesDir, "tailscale-state"))
    private var app: Application? = null // guarded by this

    /** One user of the backend at a time: a connection or the wizard's sign-in. */
    val lock = Mutex()

    /** The best network outside any VPN, for Tailscale's routes, DNS and socket binding. */
    @Volatile private var network: Network? = null

    fun app(): Application = synchronized(this) {
        app ?: start().also { app = it }
    }

    private fun start(): Application {
        GoLibrary.load()
        GoLibrary.bind(context)
        // Before Start: the Taildrop extension takes the helper it finds when the backend is built.
        Libtailscale.setShareFileHelper(NoFiles)
        val dir = File(context.noBackupFilesDir, "tailscale-backend").apply { mkdirs() }
        val started = Libtailscale.start(dir.path, "", false, appContext)
        watchNetworks()
        Log.i(TAG, "Tailscale started")
        return started
    }

    /** A LocalAPI request ([path] under /localapi/v0/); returns the body, throws on an error status. */
    fun api(method: String, path: String, body: JSONObject? = null, timeoutMs: Long = API_TIMEOUT_MS): String {
        val response = app().callLocalAPI(timeoutMs, method, "/localapi/v0/$path", body?.let { Body(it.toString().toByteArray()) })
        val text = response.bodyBytes()?.let { String(it) }.orEmpty()
        val status = response.statusCode().toInt()
        if (status !in 200..299) throw IOException("Tailscale: ${text.trim().ifEmpty { "error $status" }}")
        return text
    }

    fun editPrefs(masked: JSONObject): JSONObject = JSONObject(api("PATCH", "prefs", masked))

    /** IPN bus messages (ipn.Notify as JSON) until [NotificationManager.stop]. */
    fun watch(mask: Long, onNotify: (JSONObject) -> Unit): NotificationManager =
        app().watchNotifications(mask, object : NotificationCallback {
            override fun onNotify(p0: ByteArray) {
                runCatching { JSONObject(String(p0)) }.getOrNull()?.let(onNotify)
            }
        })

    fun profiles(): List<JSONObject> = JSONArray(api("GET", "profiles/")).let { list -> List(list.length()) { list.getJSONObject(it) } }

    fun currentProfileId(): String = JSONObject(api("GET", "profiles/current")).optString("ID")

    /** Deletes the login profiles no Pathfinder profile or pending sign-in refers to. */
    fun prune(known: Set<String>) {
        profiles().map { it.optString("ID") }.filter { it.isNotEmpty() && it !in known }.forEach { id ->
            runCatching { api("DELETE", "profiles/$id") }.onSuccess { Log.i(TAG, "Removed an unused login profile") }
        }
    }

    /**
     * Logs the current (new) login profile in to [controlUrl] as [hostname] (empty: the phone's
     * name): with [authKey] directly, else through the browser (BrowseToURL on the bus). Prefs are
     * edited first and passed whole to start, which resets the control client, as Tailscale's app does.
     */
    fun login(controlUrl: String, hostname: String, authKey: String?) {
        val masked = JSONObject()
            .put("ControlURL", controlUrl).put("ControlURLSet", true)
            .put("Hostname", hostname).put("HostnameSet", true)
        if (authKey != null) masked.put("LoggedOut", false).put("LoggedOutSet", true)
        val prefs = editPrefs(masked).put("WantRunning", true)
        val options = JSONObject().put("UpdatePrefs", prefs)
        if (authKey != null) options.put("AuthKey", authKey)
        api("POST", "start", options)
        if (authKey == null) api("POST", "login-interactive")
    }

    private val appContext = object : AppContext {
        override fun log(tag: String, logLine: String) {
            Log.i(TAG, logLine)
        }

        override fun encryptToPref(key: String, value: String) = store.write(key, value)
        override fun decryptFromPref(key: String): String = store.read(key)
        override fun getStateStoreKeysJSON(): String = store.stateKeysJson()
        override fun getOSVersion(): String = Build.VERSION.RELEASE
        override fun getSDKInt(): Long = Build.VERSION.SDK_INT.toLong()
        override fun getDeviceName(): String = phoneName(context)
        override fun getInstallSource(): String = "pathfinder"
        // No silent fallback to Google's resolvers: the networks' own DNS servers come from watchNetworks.
        override fun shouldUseGoogleDNSFallback() = false
        override fun isChromeOS() = false
        override fun isClientLoggingEnabled() = false
        override fun getInterfacesAsJson(): String = interfacesJson()
        // Tailscale's own MDM keys: not used, Pathfinder has its managed configuration.
        override fun getSyspolicyStringValue(key: String): String = throw Exception(NO_SUCH_KEY)
        override fun getSyspolicyBooleanValue(key: String): Boolean = throw Exception(NO_SUCH_KEY)
        override fun getSyspolicyStringArrayJSONValue(key: String): String = throw Exception(NO_SUCH_KEY)
        override fun hardwareAttestationKeySupported() = false
        override fun hardwareAttestationKeyCreate(): String = throw UnsupportedOperationException("No hardware attestation")
        override fun hardwareAttestationKeyLoad(id: String) = throw UnsupportedOperationException("No hardware attestation")
        override fun hardwareAttestationKeyPublic(id: String): ByteArray = throw UnsupportedOperationException("No hardware attestation")
        override fun hardwareAttestationKeyRelease(id: String) = Unit
        override fun hardwareAttestationKeySign(id: String, data: ByteArray): ByteArray = throw UnsupportedOperationException("No hardware attestation")
        override fun bindSocketToNetwork(fd: Int): Boolean = bind(fd)
        override fun getUserCACertsPEM(): ByteArray = userCaPem()
    }

    private fun watchNetworks() {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                network = n
                publish(cm)
            }

            override fun onLinkPropertiesChanged(n: Network, properties: LinkProperties) {
                if (n == network) publish(cm)
            }

            override fun onLost(n: Network) {
                if (n == network) {
                    network = null
                    publish(cm)
                }
            }
        }
        val handler = Handler(Looper.getMainLooper())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            cm.registerBestMatchingNetworkCallback(request, callback, handler)
        } else {
            cm.registerNetworkCallback(request, callback, handler)
        }
    }

    /** Interface, network handle, default gateway and DNS ("servers\nsearch domains") of the network outside. */
    private fun publish(cm: ConnectivityManager) {
        val n = network
        if (n == null) {
            Libtailscale.onAndroidNetworkChanged("", 0, "", "")
            return
        }
        val properties = cm.getLinkProperties(n) ?: return
        val dns = properties.dnsServers.mapNotNull { it.hostAddress?.substringBefore('%') }.joinToString(" ") +
            (properties.domains?.takeIf { it.isNotBlank() }?.let { "\n$it" } ?: "")
        val gateway = properties.routes
            .filter { it.isDefaultRoute && it.gateway != null }
            .sortedBy { if (it.gateway is Inet4Address) 0 else 1 }
            .firstNotNullOfOrNull { it.gateway?.hostAddress?.substringBefore('%') }
            .orEmpty()
        Libtailscale.onAndroidNetworkChanged(properties.interfaceName.orEmpty(), n.networkHandle, gateway, dns)
    }

    private fun bind(fd: Int): Boolean {
        val n = network ?: return true
        return try {
            ParcelFileDescriptor.fromFd(fd).use { n.bindSocket(it.fileDescriptor) }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Binding a socket to the network failed: ${e.message}")
            false
        }
    }

    /** Go can't list interfaces on Android 11+ (netlink is blocked), so the app does it. */
    private fun interfacesJson(): String {
        val list = JSONArray()
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().forEach { i ->
            runCatching {
                val addresses = JSONArray()
                i.interfaceAddresses.forEach { a ->
                    a.address?.hostAddress?.let { addresses.put(JSONObject().put("ip", it).put("prefixLen", a.networkPrefixLength.toInt())) }
                }
                list.put(
                    JSONObject()
                        .put("name", i.name).put("index", i.index).put("mtu", i.mtu).put("up", i.isUp)
                        .put("broadcast", i.supportsMulticast()).put("loopback", i.isLoopback)
                        .put("pointToPoint", i.isPointToPoint).put("multicast", i.supportsMulticast())
                        .put("addrs", addresses),
                )
            }
        }
        return list.toString()
    }

    /** CAs the user or the MDM installed, for a control server with a private CA (Headscale). */
    private fun userCaPem(): ByteArray = try {
        val keyStore = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        keyStore.aliases().toList().filter { it.startsWith("user:") }
            .mapNotNull { keyStore.getCertificate(it) as? X509Certificate }
            .joinToString("") {
                "-----BEGIN CERTIFICATE-----\n" + Base64.encodeToString(it.encoded, Base64.DEFAULT) + "-----END CERTIFICATE-----\n"
            }
            .toByteArray()
    } catch (e: Exception) {
        ByteArray(0)
    }

    /** A request body, handed to Go in one read. */
    private class Body(private var bytes: ByteArray?) : TsInputStream {
        override fun read(): ByteArray? = bytes.also { bytes = null }
        override fun close() = Unit
    }

    /** Taildrop is not supported: every file a peer sends is refused. */
    private object NoFiles : ShareFileHelper {
        private fun refuse(): Nothing = throw IOException("Taildrop is not supported by Pathfinder VPN")
        override fun openFileWriter(fileName: String, offset: Long): TsOutputStream = refuse()
        override fun getFileURI(fileName: String): String = refuse()
        override fun renameFile(oldPath: String, targetName: String): String = refuse()
        override fun listFilesJSON(suffix: String): String = "[]"
        override fun openFileReader(name: String): TsInputStream = refuse()
        override fun deleteFile(uri: String) = Unit
        override fun getFileInfo(fileName: String): String = refuse()
    }

    companion object {
        const val TAG = "Tailscale"
        const val API_TIMEOUT_MS = 30_000L
        /** ipn.NotifyInitialState | ipn.NotifyNoNetMap: states, URLs and errors, not the whole map. */
        const val NOTIFY_STATE = (1L shl 1) or (1L shl 13)
        const val NOTIFY_CHANGES = 1L shl 13
        /** syspolicy.ErrNoSuchKey, matched by its text. */
        const val NO_SUCH_KEY = "no such key"
    }
}

internal const val ENGINE = "tailscale"

/** The name the user gave the phone (Settings → About), else its model. */
internal fun phoneName(context: Context): String =
    Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL

/** ipn.State values. */
internal object IpnState {
    const val NEEDS_LOGIN = 2
    const val NEEDS_MACHINE_AUTH = 3
    const val STOPPED = 4
    const val STARTING = 5
    const val RUNNING = 6
}

/** A non-empty string field of an ipn.Notify; Go writes empty pointers as JSON null. */
internal fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

/** The field is there and not null. */
internal fun JSONObject.present(key: String): Boolean = !isNull(key)
