package com.example.pathfinder_vpn.core.designsystem

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.browser.customtabs.CustomTabsIntent

/**
 * Opens a sign-in page in a Custom Tab. Started from an activity, the tab sits in that
 * activity's task, so [closeBrowserPages] can bring the app back once the sign-in is done (a
 * page a local listener serves, like NetBird's, never redirects to the app). Without a browser
 * that supports Custom Tabs, a plain browser; returns false when there is no browser at all.
 */
fun Context.openBrowserPage(url: String): Boolean {
    val uri = Uri.parse(url)
    return try {
        CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(this, uri)
        true
    } catch (_: ActivityNotFoundException) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).apply { if (this@openBrowserPage !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}

/** Brings this activity back over the Custom Tabs opened from it, which closes them. */
fun Activity.closeBrowserPages() {
    try {
        startActivity(Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    } catch (e: Exception) {
        Log.w("BrowserPages", "Could not return from the browser: ${e.message}")
    }
}
