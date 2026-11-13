package com.example.pathfinder_vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.example.pathfinder_vpn.config.watcher.ProvisioningFolder
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Tells the user a provisioning folder file waits for approval, and opens the Import screen. */
@Singleton
class PendingImportNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val folder: ProvisioningFolder,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val notified = mutableSetOf<String>()

    fun start() {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Configuration files", NotificationManager.IMPORTANCE_DEFAULT))
        scope.launch {
            folder.pending.collect { files ->
                if (files.isEmpty()) {
                    manager.cancel(NOTIFICATION_ID)
                    notified.clear()
                    return@collect
                }
                // Once per file content, not at every scan.
                if (!notified.addAll(files.map { it.sha256 })) return@collect
                val open = (context.packageManager.getLaunchIntentForPackage(context.packageName)
                    ?: Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(context.packageName))
                    .putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_IMPORT)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                val notification = Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(com.example.pathfinder_vpn.tunnel.service.R.drawable.ic_stat_vpn)
                    .setContentTitle("A configuration file is waiting")
                    .setContentText(files.joinToString(", ") { it.name } + ": open to review it")
                    .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                    .setAutoCancel(true)
                    .build()
                runCatching { manager.notify(NOTIFICATION_ID, notification) } // no POST_NOTIFICATIONS: the Import screen still lists it
            }
        }
    }

    private companion object {
        const val CHANNEL_ID = "provisioning"
        const val NOTIFICATION_ID = 7
    }
}
