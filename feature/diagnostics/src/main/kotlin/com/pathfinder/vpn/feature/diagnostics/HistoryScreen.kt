package com.pathfinder.vpn.feature.diagnostics

import com.pathfinder.vpn.core.designsystem.appString
import androidx.compose.ui.res.stringResource
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.pathfinder.vpn.core.database.ConnectionHistoryRepository
import com.pathfinder.vpn.core.designsystem.PathfinderTopBar
import com.pathfinder.vpn.core.model.ConnectionEvent
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val history: ConnectionHistoryRepository,
    private val collector: DiagnosticsCollector,
) : ViewModel() {
    val events: StateFlow<List<ConnectionEvent>?> =
        history.observeRecent().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _preparing = MutableStateFlow(false)
    val preparing: StateFlow<Boolean> = _preparing.asStateFlow()

    fun clear() {
        viewModelScope.launch { history.clear() }
    }

    fun share(context: Context, detailed: Boolean = false) {
        if (_preparing.value) return
        _preparing.value = true
        viewModelScope.launch {
            try {
                context.shareBundle(collector.collect(detailed))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, R.string.diag_share_failed, Toast.LENGTH_LONG).show()
            } finally {
                _preparing.value = false
            }
        }
    }
}

private fun Context.shareBundle(file: File) {
    val uri = FileProvider.getUriForFile(this, "$packageName.diagnostics", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/zip")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, appString(R.string.diag_pathfinder_vpn_diagnostics))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(file.name, uri)
    startActivity(Intent.createChooser(send, appString(R.string.diag_share_diagnostics)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
fun HistoryScreen(onBack: () -> Unit, viewModel: HistoryViewModel = hiltViewModel()) {
    val events by viewModel.events.collectAsStateWithLifecycle()
    val preparing by viewModel.preparing.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirmClear by remember { mutableStateOf(false) }
    var confirmDetails by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            PathfinderTopBar(
                title = { Text(stringResource(R.string.diag_connection_history)) },
                navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.diag_back)) } },
                actions = {
                    TextButton(onClick = { confirmClear = true }, enabled = !events.isNullOrEmpty()) { Text(stringResource(R.string.diag_clear)) }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            item {
                Column(Modifier.padding(vertical = 8.dp)) {
                    Text(stringResource(R.string.diag_diagnostics), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.diag_a_file_for_your_support_team),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = { viewModel.share(context) }, enabled = !preparing) {
                        Text(if (preparing) stringResource(R.string.diag_preparing) else stringResource(R.string.diag_share_diagnostics))
                    }
                    TextButton(onClick = { confirmDetails = true }, enabled = !preparing) {
                        Text(stringResource(R.string.diag_share_detailed))
                    }
                }
            }
            val list = events
            when {
                list == null -> Unit
                list.isEmpty() -> item { Text(stringResource(R.string.diag_nothing_yet_connections_failovers_and_drops), Modifier.padding(vertical = 16.dp)) }
                else -> {
                    var day: LocalDate? = null
                    list.forEach { event ->
                        val time = event.at.atZone(ZoneId.systemDefault())
                        if (time.toLocalDate() != day) {
                            day = time.toLocalDate()
                            item(key = "day-${event.id}") {
                                Text(
                                    time.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)),
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                                )
                            }
                        }
                        item(key = event.id) { EventRow(event) }
                    }
                }
            }
        }
    }

    if (confirmDetails) {
        AlertDialog(
            onDismissRequest = { confirmDetails = false },
            title = { Text(stringResource(R.string.diag_detailed_title)) },
            text = { Text(stringResource(R.string.diag_detailed_warning)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDetails = false
                        viewModel.share(context, detailed = true)
                    },
                ) { Text(stringResource(R.string.diag_include_details)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDetails = false }) { Text(stringResource(R.string.diag_cancel)) }
            },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.diag_clear_the_history)) },
            text = { Text(stringResource(R.string.diag_diagnostics_shared_later_won_t_include)) },
            confirmButton = {
                TextButton(onClick = { viewModel.clear(); confirmClear = false }) { Text(stringResource(R.string.diag_clear)) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.diag_cancel)) } },
        )
    }
}

@Composable
private fun EventRow(event: ConnectionEvent) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(
            event.at.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm:ss")),
            style = MaterialTheme.typography.bodySmall,
            // A minimum, not a width: at large font sizes the time wrapped into two lines.
            modifier = Modifier.widthIn(min = 64.dp).padding(top = 2.dp, end = 8.dp),
        )
        Text(
            event.describe(),
            color = if (event.failure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}
