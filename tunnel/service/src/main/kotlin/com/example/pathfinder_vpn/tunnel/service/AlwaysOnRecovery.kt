package com.example.pathfinder_vpn.tunnel.service

import android.content.Context
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.edit
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Android never restarts a force-stopped app, not even the always-on VPN (and with lockdown the
 * device stays offline). While the service runs as the always-on VPN a flag is kept on disk; every
 * normal end of the service (disconnect, revoke, final failure) clears it in onDestroy. A force stop
 * or a crash skips onDestroy, so the next process start (the user opening the app, a widget, the
 * tile) finds the flag set and reconnects. A crash restart also needs this: the system recreates
 * the bound service without calling onStartCommand.
 */
@Singleton
class AlwaysOnRecovery @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val connectionManager: ConnectionManager,
    private val host: VpnServiceHost,
) {
    private val prefs = context.getSharedPreferences("always_on_recovery", Context.MODE_PRIVATE)
    @Volatile private var recorded: Boolean? = null

    /** From the application's onCreate. */
    fun start() {
        if (!prefs.getBoolean(KEY_RUNNING, false)) return
        // If the system is starting the service itself (boot, update), let it go first.
        Handler(Looper.getMainLooper()).postDelayed(::recover, START_DELAY_MS)
    }

    private fun recover() {
        if (host.service != null) return
        if (VpnService.prepare(context) != null) {
            Log.i(TAG, "Not reconnecting: VPN consent is gone")
            record(false)
            return
        }
        Log.i(TAG, "The always-on VPN was stopped without disconnecting: reconnecting")
        try {
            connectionManager.connectDefault()
        } catch (e: Exception) { // e.g. a foreground service start refused in the background
            Log.w(TAG, "Could not reconnect", e)
        }
    }

    /** The running service reports what the system says, on every start and new tun. */
    internal fun record(alwaysOn: Boolean) {
        if (recorded == alwaysOn) return
        recorded = alwaysOn
        // commit(): a force stop right after must still find it.
        prefs.edit(commit = true) { putBoolean(KEY_RUNNING, alwaysOn) }
    }

    private companion object {
        const val TAG = "AlwaysOnRecovery"
        const val KEY_RUNNING = "running_always_on"
        const val START_DELAY_MS = 1500L
    }
}
