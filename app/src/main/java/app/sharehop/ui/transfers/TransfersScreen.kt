package app.sharehop.ui.transfers

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.sharehop.data.transfer.TransferManager
import app.sharehop.transfer.JobProgress
import app.sharehop.transfer.JobState
import app.sharehop.transfer.TransferItem
import app.sharehop.transfer.TransferJob
import app.sharehop.ui.common.EmptyState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TransfersViewModel @Inject constructor(val manager: TransferManager) : ViewModel()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransfersScreen(vm: TransfersViewModel = hiltViewModel()) {
    val jobs by vm.manager.jobs.collectAsStateWithLifecycle(emptyList())
    val progress by vm.manager.progress.collectAsStateWithLifecycle()
    var errors by remember { mutableStateOf<List<TransferItem>?>(null) }
    val scope = rememberCoroutineScope()
    Scaffold(topBar = {
        TopAppBar(title = { Text("Transfers") }, actions = { TextButton(onClick = vm.manager::clearFinished, enabled = jobs.any { it.state.isFinished }) { Text("Clear finished") } })
    }) { pad ->
        if (jobs.isEmpty()) EmptyState(Icons.Default.SwapHoriz, "No transfers", "Select files, tap Copy, open a destination and tap Paste — or use Download / Add files.", Modifier.padding(pad))
        else LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(jobs, key = { it.id }) { j ->
                JobCard(j, progress[j.id], vm.manager::pause, vm.manager::resume, vm.manager::cancel, vm.manager::retryFailed, vm.manager::remove) {
                    scope.launch { errors = vm.manager.failures(j.id) }
                }
            }
        }
    }
    errors?.let { list ->
        AlertDialog(
            onDismissRequest = { errors = null }, confirmButton = { TextButton(onClick = { errors = null }) { Text("Close") } }, title = { Text("Failed items") },
            text = { Column { list.take(20).forEach { Text("• ${it.name}: ${it.error ?: "failed"}", style = MaterialTheme.typography.bodySmall) }; if (list.size > 20) Text("…and more") } },
        )
    }
}

@Composable
fun JobCard(
    j: TransferJob, p: JobProgress?, onPause: (Long) -> Unit, onResume: (Long) -> Unit, onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit, onRemove: (Long) -> Unit, onShowErrors: () -> Unit,
) {
    val ctx = LocalContext.current
    val done = p?.doneBytes ?: j.doneBytes
    val total = p?.totalBytes ?: j.totalBytes
    val frac = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(j.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("To ${j.destLabel} · ${label(j.state)}", style = MaterialTheme.typography.bodySmall)
            if (!j.state.isFinished || j.state == JobState.COMPLETED_WITH_ERRORS) {
                Spacer(Modifier.height(8.dp))
                if (j.state == JobState.RUNNING && total <= 0) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator(progress = { frac }, Modifier.fillMaxWidth())
                val speed = p?.bytesPerSecond?.takeIf { it > 0 }?.let { "${Formatter.formatShortFileSize(ctx, it)}/s" }
                val eta = p?.etaSeconds?.let { " · ${it / 60}m ${it % 60}s left" } ?: ""
                Text("${Formatter.formatShortFileSize(ctx, done)} of ${Formatter.formatShortFileSize(ctx, total)}" + (speed?.let { " · $it" } ?: "") + eta + " · ${p?.doneItems ?: j.doneItems}/${p?.totalItems ?: j.totalItems} files", style = MaterialTheme.typography.bodySmall)
                p?.currentNames?.takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(", "), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (p?.waitingForInput == true) Text("Waiting for your decision on a name conflict", color = MaterialTheme.colorScheme.tertiary)
            }
            if (j.error != null) Text(j.error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            if (j.failedItems > 0) Text("${j.failedItems} item(s) failed", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                when (j.state) {
                    JobState.RUNNING, JobState.QUEUED -> { TextButton(onClick = { onPause(j.id) }) { Text("Pause") }; TextButton(onClick = { onCancel(j.id) }) { Text("Cancel") } }
                    JobState.PAUSED -> { TextButton(onClick = { onResume(j.id) }) { Text("Resume") }; TextButton(onClick = { onCancel(j.id) }) { Text("Cancel") } }
                    else -> {
                        if (j.failedItems > 0) { TextButton(onClick = onShowErrors) { Text("Details") }; TextButton(onClick = { onRetry(j.id) }) { Text("Retry failed") } }
                        TextButton(onClick = { onRemove(j.id) }) { Text("Remove") }
                    }
                }
            }
        }
    }
}

private fun label(s: JobState) = when (s) {
    JobState.QUEUED -> "queued"; JobState.RUNNING -> "running"; JobState.PAUSED -> "paused"; JobState.COMPLETED -> "completed"
    JobState.COMPLETED_WITH_ERRORS -> "completed with errors"; JobState.FAILED -> "failed"; JobState.CANCELLED -> "cancelled"
}
