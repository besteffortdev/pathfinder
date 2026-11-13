package com.example.pathfinder_vpn

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.compose.runtime.DisposableEffect
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.designsystem.PathfinderTheme
import com.example.pathfinder_vpn.core.model.AppSettings
import com.example.pathfinder_vpn.core.model.ThemeMode
import com.example.pathfinder_vpn.feature.adblock.AdBlockScreen
import com.example.pathfinder_vpn.feature.failover.GroupEditorScreen
import com.example.pathfinder_vpn.feature.firewall.FirewallScreen
import com.example.pathfinder_vpn.feature.failover.GroupEditorViewModel
import com.example.pathfinder_vpn.feature.home.HomeScreen
import com.example.pathfinder_vpn.feature.importing.ImportScreen
import com.example.pathfinder_vpn.feature.settings.SettingsScreen
import com.example.pathfinder_vpn.feature.splittunnel.SplitTunnelScreen
import com.example.pathfinder_vpn.feature.wizard.WizardScreen
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openRequest = intent.getStringExtra(EXTRA_OPEN)
        enableEdgeToEdge()
        setContent {
            val settings by settingsRepository.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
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
                val navController = rememberNavController()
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
                    composable("import") { ImportScreen(onBack = { navController.popBackStack() }) }
                    composable("settings") {
                        SettingsScreen(
                            onBack = { navController.popBackStack() },
                            onOpenAdBlock = { navController.navigate("adblock") },
                            onOpenFirewall = { navController.navigate("firewall") },
                        )
                    }
                    composable("adblock") { AdBlockScreen(onBack = { navController.popBackStack() }) }
                    composable("firewall") { FirewallScreen(onBack = { navController.popBackStack() }) }
                    // Ids reach the view models through SavedStateHandle.
                    composable("split/{profileId}") { SplitTunnelScreen(onDone = { navController.popBackStack() }) }
                    composable("group/{groupId}") { GroupEditorScreen(onDone = { navController.popBackStack() }) }
                    composable("wizard") { WizardScreen(onDone = { navController.popBackStack("home", inclusive = false) }) }
                    // The same wizard, filled from the profile (WizardViewModel reads profileId).
                    composable("edit/{profileId}") { WizardScreen(onDone = { navController.popBackStack("home", inclusive = false) }) }
                }
            }
        }
    }

    companion object {
        const val EXTRA_OPEN = "com.example.pathfinder_vpn.OPEN"
        const val OPEN_IMPORT = "import"
    }
}
