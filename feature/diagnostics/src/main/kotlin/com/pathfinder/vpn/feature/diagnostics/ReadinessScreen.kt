package com.pathfinder.vpn.feature.diagnostics

import android.content.ContentResolver
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.pathfinder.vpn.core.designsystem.PathfinderTopBar
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface ReadinessState {
    data object Loading : ReadinessState
    data object Failed : ReadinessState
    data class Complete(val report: ReadinessReport) : ReadinessState
}

@HiltViewModel
class ReadinessViewModel @Inject constructor(private val collector: ReadinessCollector) : ViewModel() {
    private val current = MutableStateFlow<ReadinessState>(ReadinessState.Loading)
    internal val state = current.asStateFlow()
    private val errors = Channel<Unit>(Channel.CONFLATED)
    internal val saveErrors = errors.receiveAsFlow()
    private var pending: String? = null

    init { refresh() }

    fun refresh() {
        current.value = ReadinessState.Loading
        viewModelScope.launch {
            current.value = try {
                ReadinessState.Complete(collector.snapshot())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ReadinessState.Failed
            }
        }
    }

    internal fun prepare(report: ReadinessReport) {
        pending = report.export()
    }

    fun save(resolver: ContentResolver, uri: Uri?) {
        val content = pending
        pending = null
        if (uri == null) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(content)
                    checkNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(content) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                errors.trySend(Unit)
            }
        }
    }
}

@Composable
fun ReadinessScreen(onBack: () -> Unit, viewModel: ReadinessViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
        viewModel.save(context.contentResolver, it)
    }
    LaunchedEffect(viewModel) {
        viewModel.saveErrors.collect {
            Toast.makeText(context, R.string.diag_ready_save_failed, Toast.LENGTH_LONG).show()
        }
    }
    Scaffold(
        topBar = {
            PathfinderTopBar(
                title = { Text(stringResource(R.string.diag_ready_title)) },
                navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.diag_back)) } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(stringResource(R.string.diag_ready_status), style = MaterialTheme.typography.headlineSmall)
                Text(stringResource(R.string.diag_ready_scope), style = MaterialTheme.typography.bodyMedium)
            }
            when (val result = state) {
                ReadinessState.Loading -> item {
                    Text(stringResource(R.string.diag_ready_scanning))
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
                }
                ReadinessState.Failed -> item { Text(stringResource(R.string.diag_ready_error)) }
                is ReadinessState.Complete -> {
                    item {
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                viewModel.prepare(result.report)
                                picker.launch("pathfinder-readiness.txt")
                            },
                        ) { Text(stringResource(R.string.diag_ready_export)) }
                        Text(stringResource(R.string.diag_ready_export_note), style = MaterialTheme.typography.bodySmall)
                    }
                    result.report.sections.forEach { section ->
                        item {
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(section.title, style = MaterialTheme.typography.titleMedium)
                                    section.rows.forEach { (label, value) ->
                                        Column {
                                            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                            Text(value, style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                    section.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                }
                            }
                        }
                    }
                }
            }
            if (state !is ReadinessState.Loading) item {
                OutlinedButton(onClick = viewModel::refresh, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.diag_ready_run))
                }
            }
        }
    }
}
