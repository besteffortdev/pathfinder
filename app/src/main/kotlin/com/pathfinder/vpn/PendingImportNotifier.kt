package com.pathfinder.vpn

import com.pathfinder.vpn.core.designsystem.appString
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.pathfinder.vpn.config.importer.ImportPipeline
import com.pathfinder.vpn.config.watcher.ProvisioningFolder
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Tells the user a provisioning folder file waits for approval, or that an import left out
 * profiles or groups whose name was taken; both open the Import screen.
 */
@Singleton
class PendingImportNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val folder: ProvisioningFolder,
    private val pipeline: ImportPipeline,
    private val discretion: Discretion,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val notified = mutableSetOf<String>()

    fun start() {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, appString(R.string.main_configuration_files), NotificationManager.IMPORTANCE_DEFAULT))
        scope.launch {
            folder.pending.collect { files ->
                if (files.isEmpty()) {
                    manager.cancel(NOTIFICATION_ID)
                    notified.clear()
                    return@collect
                }
                // Once per file content, not at every scan.
                if (!notified.addAll(files.map { it.sha256 })) return@collect
                post(
                    manager, NOTIFICATION_ID,
                    appString(R.string.main_a_configuration_file_is_waiting),
                    files.joinToString(", ") { it.name } + appString(R.string.main_open_to_review_it),
                )
            }
        }
        scope.launch {
            pipeline.ignoredNames.collect { ignored ->
                post(
                    manager, NAMES_NOTIFICATION_ID,
                    appString(R.string.main_some_items_were_not_imported),
                    appString(R.string.main_names_already_used, ignored.fileName, ignored.names.joinToString(", ")),
                )
            }
        }
    }

    private suspend fun post(manager: NotificationManager, id: Int, fullTitle: String, fullText: String) {
        val discreet = discretion.active()
        val title = if (discreet) appString(R.string.main_action_needed) else fullTitle
        val text = if (discreet) appString(R.string.main_tap_to_open) else fullText
        val open = (context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(context.packageName))
            .putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_IMPORT)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(notificationIcon(discreet))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(id, notification) } // no POST_NOTIFICATIONS: the Import screen still lists it
    }

    private companion object {
        const val CHANNEL_ID = "provisioning"
        const val NOTIFICATION_ID = 7
        const val NAMES_NOTIFICATION_ID = 8
    }
}
