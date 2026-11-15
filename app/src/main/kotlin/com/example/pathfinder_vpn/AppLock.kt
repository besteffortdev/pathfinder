package com.example.pathfinder_vpn

import com.example.pathfinder_vpn.core.designsystem.appString
import androidx.compose.ui.res.stringResource
import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pathfinder_vpn.core.designsystem.AppLockGate
import com.example.pathfinder_vpn.core.designsystem.PathfinderTopBar
import com.example.pathfinder_vpn.core.model.AppLockMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * Settings → App lock: the device's screen lock before opening the app or changing anything.
 * One unlock lasts for the process until the app has been out of sight for [RELOCK_AFTER_MS];
 * a new process starts locked. Widgets, the tile and the notification are not locked.
 */
internal object AppLockSession {
    const val RELOCK_AFTER_MS = 60_000L

    val unlocked = MutableStateFlow(false)

    /** A prompt is up; the device PIN screen stops the activity, which must not count as leaving. */
    var authenticating = false
    private var hiddenSince: Long? = null

    fun onStop() {
        if (hiddenSince == null) hiddenSince = SystemClock.elapsedRealtime()
    }

    fun onStart() {
        val since = hiddenSince ?: return
        hiddenSince = null
        if (!authenticating && SystemClock.elapsedRealtime() - since >= RELOCK_AFTER_MS) unlocked.value = false
    }
}

/** [AppLockGate] for [MainActivity]: the platform BiometricPrompt with the device PIN as fallback. */
internal class ActivityAppLock(private val activity: Activity, private val mode: AppLockMode) : AppLockGate {
    override val available: Boolean
        get() = activity.getSystemService(KeyguardManager::class.java).isDeviceSecure

    /** Without a device screen lock there is nothing to ask for, so nothing is locked. */
    fun locks(covers: Boolean): Boolean = covers && !AppLockSession.unlocked.value && available

    override fun guard(action: () -> Unit) {
        if (locks(mode != AppLockMode.OFF)) authenticate(onSuccess = action) else action()
    }

    override fun confirm(onSuccess: () -> Unit) = authenticate(onSuccess = onSuccess)

    fun authenticate(onSuccess: () -> Unit = {}, onError: (String) -> Unit = {}) {
        if (AppLockSession.authenticating) return
        AppLockSession.authenticating = true
        // A neutral title: the prompt shows over a discreet icon too.
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(appString(R.string.main_unlock_to_continue))
            .setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)
            .build()
        prompt.authenticate(
            CancellationSignal(),
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    AppLockSession.authenticating = false
                    AppLockSession.unlocked.value = true
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    AppLockSession.authenticating = false
                    onError(errString.toString())
                }
            },
        )
    }
}

/**
 * Shows [content] once unlocked when [covers] is true; otherwise a lock screen that asks once by
 * itself. Content is left out, not covered, so dialogs it had open don't stay on top.
 */
@Composable
internal fun LockGate(lock: ActivityAppLock, covers: Boolean, onBack: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val unlocked by AppLockSession.unlocked.collectAsStateWithLifecycle()
    if (unlocked || !lock.locks(covers)) content() else LockScreen(lock, onBack)
}

@Composable
private fun LockScreen(lock: ActivityAppLock, onBack: (() -> Unit)?) {
    var error by remember { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        // Once per showing: asking again after a cancel would trap the user in the prompt.
        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
        lock.authenticate(onError = { error = it })
    }
    Scaffold(
        topBar = {
            PathfinderTopBar(
                title = { Text(stringResource(R.string.main_locked)) },
                navigationIcon = { onBack?.let { TextButton(onClick = it) { Text(stringResource(R.string.main_back)) } } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.main_unlock_with_your_fingerprint_face_or), textAlign = TextAlign.Center)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Button(onClick = { error = null; lock.authenticate(onError = { error = it }) }) { Text(stringResource(R.string.main_unlock)) }
        }
    }
}
