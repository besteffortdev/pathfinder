package com.pathfinder.vpn

import com.pathfinder.vpn.core.designsystem.AppStrings
import android.app.Application
import com.pathfinder.vpn.config.managed.ManagedPolicyApplier
import com.pathfinder.vpn.config.watcher.ProvisioningWatcher
import com.pathfinder.vpn.tunnel.orchestrator.ThroughputMonitor
import com.pathfinder.vpn.tunnel.service.AlwaysOnRecovery
import com.pathfinder.vpn.tunnel.service.NetworkRulesWatcher
import com.pathfinder.vpn.tunnel.packet.BlocklistUpdater
import com.pathfinder.vpn.widget.WidgetUpdater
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
