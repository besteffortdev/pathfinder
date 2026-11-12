package com.example.pathfinder_vpn

import android.app.Application
import com.example.pathfinder_vpn.config.managed.ManagedPolicyApplier
import com.example.pathfinder_vpn.config.watcher.ProvisioningWatcher
import com.example.pathfinder_vpn.widget.WidgetUpdater
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class PathfinderApp : Application() {
    @Inject lateinit var managedPolicyApplier: ManagedPolicyApplier
    @Inject lateinit var provisioningWatcher: ProvisioningWatcher
    @Inject lateinit var appIconSwitcher: AppIconSwitcher
    @Inject lateinit var widgetUpdater: WidgetUpdater

    override fun onCreate() {
        super.onCreate()
        // These also run when always-on VPN starts the service at boot.
        managedPolicyApplier.start()
        provisioningWatcher.start()
        appIconSwitcher.start()
        widgetUpdater.start()
    }
}
