package com.example.pathfinder_vpn.core.designsystem

import android.content.Context
import androidx.annotation.StringRes

/**
 * String resources outside composition (view models, notifications, widgets, form checks).
 * Composables use `stringResource`. [AppStrings.init] runs in Application.onCreate; the
 * application context follows the current locale, including a per-app language.
 */
object AppStrings {
    @Volatile private var resolve: ((Int, Array<out Any?>) -> String)? = null

    fun init(context: Context) {
        val app = context.applicationContext
        resolve = { id, args -> if (args.isEmpty()) app.getString(id) else app.getString(id, *args) }
    }

    /** Unit tests: resolves ids without Android (e.g. from the module's strings.xml). */
    fun useForTests(resolver: (Int, Array<out Any?>) -> String) {
        resolve = resolver
    }

    internal fun get(id: Int, args: Array<out Any?>): String =
        (resolve ?: error("AppStrings.init was not called")).invoke(id, args)
}

/** The string resource [id], formatted with [args] like `getString`. */
fun appString(@StringRes id: Int, vararg args: Any?): String = AppStrings.get(id, args)
