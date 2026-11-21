package com.example.pathfinder_vpn.config.watcher

import android.content.Context
import android.os.FileObserver
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.pathfinder_vpn.config.format.ProvisioningParser
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * When the folder is scanned: at app start (which includes a boot with always-on VPN), every
 * 15 minutes, on folder changes while the process lives (all files access only), and on demand.
 */
@Singleton
class ProvisioningWatcher @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val folder: ProvisioningFolder,
    private val policy: ManagedPolicyRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val triggers = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var observer: FileObserver? = null

    init {
        @OptIn(FlowPreview::class)
        scope.launch {
            triggers.debounce(DEBOUNCE_MS).collect {
                try {
                    folder.scan()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Provisioning scan failed", e)
                }
            }
        }
    }

    fun start() {
        val periodic = PeriodicWorkRequestBuilder<ProvisioningScanWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, periodic)
        // The first value also does the start-up scan; later ones follow the MDM moving the folder
        // or delivering the key that opens files waiting in it.
        scope.launch { policy.policy.map { it.provisioningDirectory to it.provisioningDecryptionKey }.distinctUntilChanged().collect { refresh() } }
    }

    /** Re-reads folder access (after a permission grant or a folder pick) and scans. */
    fun refresh() {
        scope.launch {
            watch(folder.access())
            triggers.tryEmit(Unit)
        }
    }

    @Synchronized
    private fun watch(access: FolderAccess) {
        observer?.stopWatching()
        observer = null
        val dir = (access as? FolderAccess.AllFiles)?.dir ?: return
        dir.mkdirs()
        observer = object : FileObserver(dir, CLOSE_WRITE or MOVED_TO) {
            override fun onEvent(event: Int, path: String?) {
                if (path != null && ProvisioningParser.isProvisioningFile(path)) triggers.tryEmit(Unit)
            }
        }.also { it.startWatching() }
    }

    private companion object {
        const val TAG = "ProvisioningWatcher"
        const val WORK_NAME = "provisioning-scan"
        const val DEBOUNCE_MS = 1_000L
    }
}

/** Periodic scan; WorkManager also reschedules it after a reboot. */
class ProvisioningScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        EntryPointAccessors.fromApplication(applicationContext, WatcherEntryPoint::class.java).folder().scan()
        return Result.success()
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface WatcherEntryPoint {
    fun folder(): ProvisioningFolder
}
