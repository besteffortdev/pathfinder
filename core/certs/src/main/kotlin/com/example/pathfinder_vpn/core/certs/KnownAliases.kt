package com.example.pathfinder_vpn.core.certs

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * KeyChain aliases this app has been granted: picked in the system chooser, or read for a
 * profile (an alias the device admin granted). Android can't list them, so automatic choices
 * (the WebSocket relay's client certificate) pick from these.
 */
@Singleton
class KnownAliases @Inject constructor(@ApplicationContext private val context: Context) {
    fun all(): List<String> = prefs(context).getStringSet(KEY, null).orEmpty().sorted()

    fun forget(alias: String) {
        val now = all().toSet()
        if (alias in now) prefs(context).edit().putStringSet(KEY, now - alias).apply()
    }

    internal companion object {
        private const val KEY = "aliases"

        private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("keychain_aliases", Context.MODE_PRIVATE)

        fun remember(context: Context, alias: String) {
            val now = prefs(context).getStringSet(KEY, null).orEmpty()
            if (alias !in now) prefs(context).edit().putStringSet(KEY, now + alias).apply()
        }
    }
}
