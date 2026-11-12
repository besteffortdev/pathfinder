package com.example.pathfinder_vpn.tunnel.packet

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.pathfinder_vpn.core.model.FilterPolicy
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The effective filter policy: user settings, provisioning files and managed configuration. Bound by config/managed. */
interface FilterPolicySource {
    val policy: Flow<FilterPolicy>
}

data class BlocklistStatus(val url: String, val domains: Int, val updatedAt: Long?, val error: String?)

/**
 * Downloaded blocklists (design 7.3, Mode B): one hash file per URL, so a failed download keeps the
 * last good copy, merged into [domains] for the packet filter.
 */
@Singleton
class BlocklistStore @Inject constructor(@ApplicationContext context: Context) {
    private val dir = File(context.filesDir, "blocklists")
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _domains = MutableStateFlow(DomainSet.EMPTY)
    private val _status = MutableStateFlow<List<BlocklistStatus>>(emptyList())
    private val _updating = MutableStateFlow(false)

    val domains: StateFlow<DomainSet> = _domains
    val status: StateFlow<List<BlocklistStatus>> = _status
    val updating: StateFlow<Boolean> = _updating

    init {
        scope.launch { mutex.withLock { load() } }
    }

    /** Downloads every list in [urls] and drops the files of lists no longer configured. */
    suspend fun update(urls: List<String>): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            _updating.value = true
            try {
                dir.mkdirs()
                val previous = readStatus().associateBy { it.url }
                val results = urls.distinct().map { url ->
                    try {
                        val set = download(url)
                        writeHashes(fileFor(url), set.toArray())
                        BlocklistStatus(url, set.size, System.currentTimeMillis(), null)
                    } catch (e: IOException) {
                        Log.w(TAG, "Blocklist $url: ${e.message}")
                        val old = previous[url]
                        BlocklistStatus(url, old?.domains ?: 0, old?.updatedAt, e.message ?: e.javaClass.simpleName)
                    }
                }
                val keep = urls.map { fileFor(it).name }.toSet() + STATUS
                dir.listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
                writeStatus(results)
                load()
                results.all { it.error == null }
            } finally {
                _updating.value = false
            }
        }
    }

    private fun load() {
        val status = readStatus()
        val builder = DomainSet.Builder()
        status.forEach { list ->
            runCatching { readHashes(fileFor(list.url)) }.getOrNull()?.let { builder.addAll(DomainSet.fromHashes(it)) }
        }
        _domains.value = builder.build()
        _status.value = status
    }

    private fun download(url: String): DomainSet {
        if (!url.startsWith("https://")) throw IOException("only https:// lists are downloaded")
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            val builder = DomainSet.Builder()
            var bytes = 0L
            connection.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    bytes += line.length + 1
                    if (bytes > MAX_LIST_BYTES) throw IOException("larger than ${MAX_LIST_BYTES / 1_000_000} MB")
                    BlocklistParser.parseLine(line, builder::add)
                }
            }
            if (builder.size == 0) throw IOException("no domains found: not a hosts file or domain list?")
            return builder.build()
        } finally {
            connection.disconnect()
        }
    }

    private fun fileFor(url: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return File(dir, digest.take(12).joinToString("") { "%02x".format(it) } + ".bin")
    }

    private fun writeHashes(file: File, hashes: LongArray) {
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { out ->
            out.writeInt(hashes.size)
            hashes.forEach(out::writeLong)
        }
        if (!tmp.renameTo(file)) throw IOException("could not save the list")
    }

    private fun readHashes(file: File): LongArray = DataInputStream(file.inputStream().buffered()).use { input ->
        val n = input.readInt()
        if (n !in 0..MAX_DOMAINS) throw IOException("corrupt list file")
        LongArray(n) { input.readLong() }
    }

    /** One line per list: url, domain count, update time, error. Tabs never occur in a URL we accept. */
    private fun readStatus(): List<BlocklistStatus> = runCatching {
        File(dir, STATUS).readLines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 4) null else BlocklistStatus(f[0], f[1].toIntOrNull() ?: 0, f[2].toLongOrNull(), f[3].ifEmpty { null })
        }
    }.getOrDefault(emptyList())

    private fun writeStatus(list: List<BlocklistStatus>) {
        File(dir, STATUS).writeText(
            list.joinToString("") { "${it.url}\t${it.domains}\t${it.updatedAt ?: ""}\t${it.error?.replace(Regex("[\t\n]"), " ") ?: ""}\n" },
        )
    }

    private companion object {
        const val TAG = "Blocklists"
        const val STATUS = "status.tsv"
        const val TIMEOUT_MS = 30_000
        const val MAX_LIST_BYTES = 64_000_000L
        const val MAX_DOMAINS = 10_000_000
    }
}

/** Keeps the downloaded lists in step with the policy: at once when the URLs change, then daily. */
@Singleton
class BlocklistUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val source: FilterPolicySource,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun start() {
        scope.launch {
            source.policy.map { it.blocklistUrls }.distinctUntilChanged().collect { urls ->
                val work = WorkManager.getInstance(context)
                if (urls.isEmpty()) {
                    work.cancelUniqueWork(PERIODIC)
                    work.enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<BlocklistWorker>().build())
                } else {
                    val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                    work.enqueueUniqueWork(
                        NOW, ExistingWorkPolicy.REPLACE,
                        OneTimeWorkRequestBuilder<BlocklistWorker>().setConstraints(online).build(),
                    )
                    work.enqueueUniquePeriodicWork(
                        PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
                        PeriodicWorkRequestBuilder<BlocklistWorker>(1, TimeUnit.DAYS).setConstraints(online).build(),
                    )
                }
            }
        }
    }

    /** "Update now" in the ad blocking screen. */
    fun updateNow() {
        val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<BlocklistWorker>().setConstraints(online).build())
    }

    private companion object {
        const val NOW = "blocklists-now"
        const val PERIODIC = "blocklists-daily"
    }
}

class BlocklistWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, BlocklistEntryPoint::class.java)
        val urls = deps.filterPolicySource().policy.first().blocklistUrls
        val ok = deps.blocklistStore().update(urls)
        return if (ok || runAttemptCount >= 3) Result.success() else Result.retry()
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface BlocklistEntryPoint {
    fun filterPolicySource(): FilterPolicySource
    fun blocklistStore(): BlocklistStore
}
