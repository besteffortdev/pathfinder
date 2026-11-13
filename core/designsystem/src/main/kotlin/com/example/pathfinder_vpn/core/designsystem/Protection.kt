package com.example.pathfinder_vpn.core.designsystem

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.util.WeakHashMap

/** The app lock as screens see it; the app provides it through [LocalAppLock]. */
interface AppLockGate {
    /** The device has a screen lock (PIN, pattern or password) the app lock can use. */
    val available: Boolean

    /** Runs [action] at once, or after the user unlocks when the app lock covers changes. */
    fun guard(action: () -> Unit)

    /** Always asks for the screen lock (fingerprint, face or PIN), then runs [onSuccess]. */
    fun confirm(onSuccess: () -> Unit)
}

/** No lock: previews, tests, and screens shown before the app sets one. */
val LocalAppLock = staticCompositionLocalOf<AppLockGate> {
    object : AppLockGate {
        override val available = false
        override fun guard(action: () -> Unit) = action()
        override fun confirm(onSuccess: () -> Unit) = onSuccess()
    }
}

/**
 * While in composition, keeps this screen out of screenshots, screen recordings, casting and the
 * recents thumbnail (FLAG_SECURE). For screens that show keys or passwords.
 */
@Composable
fun SecureScreen() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = view.context.findActivity()?.window
        window?.let(SecureWindows::acquire)
        onDispose { window?.let(SecureWindows::release) }
    }
}

/** For dialogs that show keys or passwords: dialogs are their own windows, so [SecureScreen] doesn't cover them. */
val SecureDialogProperties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

/** Counts secure screens per window, so leaving one doesn't clear the flag another still needs. */
private object SecureWindows {
    private val counts = WeakHashMap<Window, Int>()

    fun acquire(window: Window) {
        val count = counts[window] ?: 0
        if (count == 0) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        counts[window] = count + 1
    }

    fun release(window: Window) {
        val count = (counts[window] ?: return) - 1
        if (count > 0) {
            counts[window] = count
        } else {
            counts.remove(window)
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
