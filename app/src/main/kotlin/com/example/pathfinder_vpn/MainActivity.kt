package com.example.pathfinder_vpn

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.compose.runtime.DisposableEffect
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.designsystem.LocalAppLock
import com.example.pathfinder_vpn.core.designsystem.PathfinderTheme
import com.example.pathfinder_vpn.core.model.AppLockMode
import com.example.pathfinder_vpn.core.model.AppSettings
import com.example.pathfinder_vpn.core.model.ThemeMode
import com.example.pathfinder_vpn.core.model.effectiveAppLock
import com.example.pathfinder_vpn.feature.adblock.AdBlockScreen
import com.example.pathfinder_vpn.feature.failover.GroupEditorScreen
import com.example.pathfinder_vpn.feature.firewall.FirewallScreen
import com.example.pathfinder_vpn.feature.failover.GroupEditorViewModel
import com.example.pathfinder_vpn.feature.home.HomeScreen
import com.example.pathfinder_vpn.feature.importing.ImportScreen
import com.example.pathfinder_vpn.feature.settings.SettingsScreen
import com.example.pathfinder_vpn.feature.diagnostics.HistoryScreen
import com.example.pathfinder_vpn.feature.splittunnel.SplitTunnelScreen
import com.example.pathfinder_vpn.feature.wizard.WizardScreen
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.combine

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var policyRepository: ManagedPolicyRepository

    /** A screen to open on top of Home, from a notification. */
    private var openRequest by mutableStateOf<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openRequest = intent.getStringExtra(EXTRA_OPEN)
    }

    override fun onStart() {
        super.onStart()
        AppLockSession.onStart()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) AppLockSession.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openRequest = intent.getStringExtra(EXTRA_OPEN)
        enableEdgeToEdge()
        // The managed app_lock wins over the user's choice.
        val lockModes = combine(settingsRepository.settings, policyRepository.policy, ::effectiveAppLock)
        setContent {
            val settings by settingsRepository.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
            // Null until read: nothing is shown before the app knows whether it is locked.
            val lockMode by lockModes.collectAsStateWithLifecycle(initialValue = null)
            val policy by policyRepository.policy.collectAsStateWithLifecycle()
            val darkTheme = when (policy.theme ?: settings.theme) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            // Status bar icons follow the app's theme (dark by default), not the system's.
            DisposableEffect(darkTheme) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }
            PathfinderTheme(darkTheme = darkTheme) {
                val mode = lockMode
                if (mode == null) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
                } else {
                    AppContent(mode)
                }
            }
        }
    }

    @Composable
    private fun AppContent(mode: AppLockMode) {
        val lock = remember(mode) { ActivityAppLock(this, mode) }
        // A locked app keeps its screens out of the recents thumbnail too.
        LaunchedEffect(mode) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(mode != AppLockMode.OPEN)
        }
        // Outside the gate, so the back stack survives a relock.
        val navController = rememberNavController()
        CompositionLocalProvider(LocalAppLock provides lock) {
            LockGate(lock, covers = mode == AppLockMode.OPEN) {
                LaunchedEffect(openRequest) {
                    if (openRequest == OPEN_IMPORT) navController.navigate("import") { launchSingleTop = true }
                    openRequest = null
                }
                NavHost(navController, startDestination = "home") {
                    composable("home") {
                        HomeScreen(
                            onOpenSettings = { navController.navigate("settings") },
                            onAddProfile = { navController.navigate("wizard") },
                            onOpenImport = { navController.navigate("import") },
                            onOpenSplitTunnel = { navController.navigate("split/$it") },
                            onEditGroup = { navController.navigate("group/${it ?: GroupEditorViewModel.NEW}") },
                            onEditProfile = { navController.navigate("edit/$it") },
                        )
                    }
                    // Every other screen changes something: locked with "changes" too.
                    val back: () -> Unit = { navController.popBackStack() }
                    locked("import", lock, mode, navController) { ImportScreen(onBack = back) }
                    locked("settings", lock, mode, navController) {
                        SettingsScreen(
                            onBack = back,
                            onOpenAdBlock = { navController.navigate("adblock") },
                            onOpenFirewall = { navController.navigate("firewall") },
                            onOpenHistory = { navController.navigate("history") },
                        )
                    }
                    locked("adblock", lock, mode, navController) { AdBlockScreen(onBack = back) }
                    locked("firewall", lock, mode, navController) { FirewallScreen(onBack = back) }
                    locked("history", lock, mode, navController) { HistoryScreen(onBack = back) }
                    // Ids reach the view models through SavedStateHandle.
                    locked("split/{profileId}", lock, mode, navController) { SplitTunnelScreen(onDone = back) }
                    locked("group/{groupId}", lock, mode, navController) { GroupEditorScreen(onDone = back) }
                    val toHome: () -> Unit = { navController.popBackStack("home", inclusive = false) }
                    locked("wizard", lock, mode, navController) { WizardScreen(onDone = toHome) }
                    // The same wizard, filled from the profile (WizardViewModel reads profileId).
                    locked("edit/{profileId}", lock, mode, navController) { WizardScreen(onDone = toHome) }
                }
            }
        }
    }

    private fun NavGraphBuilder.locked(
        route: String,
        lock: ActivityAppLock,
        mode: AppLockMode,
        navController: NavHostController,
        content: @Composable () -> Unit,
    ) = composable(route) {
        LockGate(lock, covers = mode != AppLockMode.OFF, onBack = { navController.popBackStack() }, content = content)
    }

    companion object {
        const val EXTRA_OPEN = "com.example.pathfinder_vpn.OPEN"
        const val OPEN_IMPORT = "import"
    }
}
