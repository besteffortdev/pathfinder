package com.pathfinder.vpn.tunnel.orchestrator

import android.util.Log
import com.pathfinder.vpn.core.database.ConnectionHistoryRepository
import com.pathfinder.vpn.core.model.ConnectionEvent
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Writes to the connection history. */
fun interface ConnectionRecorder {
    fun record(kind: ConnectionEvent.Kind, profileName: String?, target: String?, detail: String?)
}

/** Records the connection history without ever making a session wait for the database. */
@Singleton
class ConnectionLog @Inject constructor(private val history: ConnectionHistoryRepository) : ConnectionRecorder {
    private val queue = Channel<ConnectionEvent>(Channel.UNLIMITED)

    init {
        // One writer keeps the events in order.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            for (event in queue) {
                try {
                    history.add(event)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Cannot record ${event.kind}: ${e.message}")
                }
            }
        }
    }

    override fun record(kind: ConnectionEvent.Kind, profileName: String?, target: String?, detail: String?) {
        val event = ConnectionEvent(Instant.now(), kind, profileName, target, detail)
        Log.i(TAG, event.describe())
        queue.trySend(event)
    }

    private companion object {
        const val TAG = "ConnectionLog"
    }
}
