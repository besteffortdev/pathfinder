package com.example.pathfinder_vpn

import android.app.Application
import com.example.pathfinder_vpn.config.watcher.ProvisioningWatcher
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class PathfinderApp : Application() {
    @Inject lateinit var provisioningWatcher: ProvisioningWatcher

    override fun onCreate() {
        super.onCreate()
        // Also runs when always-on VPN starts the service at boot.
        provisioningWatcher.start()
    }
}
