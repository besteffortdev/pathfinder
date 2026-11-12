package com.example.pathfinder_vpn

import android.app.Application
import com.example.pathfinder_vpn.config.managed.ManagedPolicyApplier
import com.example.pathfinder_vpn.config.watcher.ProvisioningWatcher
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class PathfinderApp : Application() {
    @Inject lateinit var managedPolicyApplier: ManagedPolicyApplier
    @Inject lateinit var provisioningWatcher: ProvisioningWatcher

    override fun onCreate() {
        super.onCreate()
        // Both also run when always-on VPN starts the service at boot.
        managedPolicyApplier.start()
        provisioningWatcher.start()
    }
}
