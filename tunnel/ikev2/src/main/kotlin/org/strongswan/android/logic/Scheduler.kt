package org.strongswan.android.logic

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.annotation.Keep
import java.util.PriorityQueue
import java.util.UUID

/**
 * charon's scheduler on Android 6+: jobs (rekeying, keepalives, DPD) wake the device through
 * alarms, which still fire in Doze. Same JNI contract and logic as strongSwan's Scheduler.java,
 * except that it falls back to inexact alarms when exact ones are not allowed (Android 12+
 * without the "Alarms & reminders" access), where upstream would throw.
 */
@Keep
class Scheduler(private val context: Context) : BroadcastReceiver() {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val jobs = PriorityQueue<Job>(compareBy { it.time }) // guarded by this
    private val action = context.packageName + ".charon.EXECUTE_JOB"

    // Below API 33 the flag is ignored; the intent is package-scoped either way.
    @SuppressLint("InlinedApi")
    private val registered = context.registerReceiver(this, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)

    fun Terminate() {
        synchronized(this) { jobs.clear() }
        alarms.cancel(intent())
        context.unregisterReceiver(this)
    }

    fun allocateId(): String = UUID.randomUUID().toString()

    fun scheduleJob(id: String, ms: Long) {
        synchronized(this) {
            val job = Job(id, System.currentTimeMillis() + ms)
            jobs.add(job)
            if (job === jobs.peek()) alarmAt(job.time) // earlier than all others
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val due = mutableListOf<Job>()
        val now = System.currentTimeMillis()
        synchronized(this) {
            while (jobs.peek()?.let { it.time <= now } == true) due += jobs.remove()
            jobs.peek()?.let { alarmAt(it.time) }
        }
        due.forEach { executeJob(it.id) }
    }

    external fun executeJob(id: String)

    private fun alarmAt(time: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, intent())
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, intent())
        }
    }

    private fun intent(): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE,
    )

    private class Job(val id: String, val time: Long)
}
