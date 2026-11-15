package com.example.pathfinder_vpn

import com.example.pathfinder_vpn.core.designsystem.AppStrings
import android.app.Application
import com.example.pathfinder_vpn.config.managed.ManagedPolicyApplier
import com.example.pathfinder_vpn.config.watcher.ProvisioningWatcher
import com.example.pathfinder_vpn.tunnel.orchestrator.ThroughputMonitor
import com.example.pathfinder_vpn.tunnel.service.AlwaysOnRecovery
import com.example.pathfinder_vpn.tunnel.service.NetworkRulesWatcher
import com.example.pathfinder_vpn.tunnel.packet.BlocklistUpdater
import com.example.pathfinder_vpn.widget.WidgetUpdater
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class PathfinderApp : Application() {
    @Inject lateinit var managedPolicyApplier: ManagedPolicyApplier
    @Inject lateinit var provisioningWatcher: ProvisioningWatcher
    @Inject lateinit var appIconSwitcher: AppIconSwitcher
    @Inject lateinit var widgetUpdater: WidgetUpdater
    @Inject lateinit var blocklistUpdater: BlocklistUpdater
    @Inject lateinit var throughputMonitor: ThroughputMonitor
    @Inject lateinit var alwaysOnRecovery: AlwaysOnRecovery
    @Inject lateinit var pendingImportNotifier: PendingImportNotifier
    @Inject lateinit var networkRulesWatcher: NetworkRulesWatcher
    @Inject lateinit var signInNotifier: SignInNotifier
    @Inject lateinit var engineFilesPruner: EngineFilesPruner

    override fun onCreate() {
        // Before Hilt builds anything that may format text.
        AppStrings.init(this)
        super.onCreate()
        // These also run when always-on VPN starts the service at boot.
        managedPolicyApplier.start()
        provisioningWatcher.start()
        appIconSwitcher.start()
        widgetUpdater.start()
        blocklistUpdater.start()
        throughputMonitor.start()
        alwaysOnRecovery.start()
        pendingImportNotifier.start()
        networkRulesWatcher.start()
        signInNotifier.start()
        engineFilesPruner.start()
    }
}
