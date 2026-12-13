package app.sharehop.ui.home

import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.sharehop.data.db.FavoriteDao
import app.sharehop.data.fs.FS_LOCAL
import app.sharehop.data.fs.LocalRoots
import app.sharehop.data.fs.smbFsId
import app.sharehop.data.servers.ServerRepository
import app.sharehop.data.transfer.TransferManager
import app.sharehop.transfer.JobState
import app.sharehop.ui.common.SectionTitle
import app.sharehop.ui.common.formatSize
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    favorites: FavoriteDao, servers: ServerRepository, transfers: TransferManager, private val roots: LocalRoots,
) : ViewModel() {
    val favs = favorites.observeAll()
    val servers = servers.observe()
    val jobs = transfers.jobs
    suspend fun grant(tree: Uri) = roots.add(tree)
    /** (used, total) bytes. StatFs touches the file system, so it is read on IO, never during composition. */
    val storage = kotlinx.coroutines.flow.MutableStateFlow(0L to 0L)
    init {
        viewModelScope.launch {
            roots.refresh()
            storage.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { val s = StatFs(Environment.getExternalStorageDirectory().path); (s.totalBytes - s.availableBytes) to s.totalBytes }.getOrDefault(0L to 0L)
            }
        }
    }
}

private data class Quick(val label: String, val icon: ImageVector, val docId: String)
private val QUICK = listOf(
    Quick("Documents", Icons.Default.Description, "primary:Documents"), Quick("Pictures", Icons.Default.Image, "primary:Pictures"),
    Quick("Camera", Icons.Default.PhotoCamera, "primary:DCIM"), Quick("Movies", Icons.Default.Movie, "primary:Movies"),
    Quick("Music", Icons.Default.MusicNote, "primary:Music"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpen: (fsId: String, dirId: String, title: String) -> Unit, onAddServer: () -> Unit, onTransfers: () -> Unit, vm: HomeViewModel = hiltViewModel()) {
    val ctx = LocalContext.current
    val favs by vm.favs.collectAsStateWithLifecycle(emptyList())
    val servers by vm.servers.collectAsStateWithLifecycle(emptyList())
    val jobs by vm.jobs.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    val storage by vm.storage.collectAsStateWithLifecycle()
    val used = storage.first
    val total = storage.second
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch { vm.grant(uri)?.let { onOpen(FS_LOCAL, it.id, it.name) } }
    }
    Scaffold(topBar = { TopAppBar(title = { Text("ShareHop") }) }, floatingActionButton = {
        ExtendedFloatingActionButton(onClick = onAddServer, icon = { Icon(Icons.Default.AddLink, null) }, text = { Text("Connect to server") })
    }) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(bottom = 96.dp)) {
            item {
                Card(Modifier.fillMaxWidth().padding(16.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Internal storage", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { if (total > 0) used.toFloat() / total else 0f }, Modifier.fillMaxWidth())
                        Text(if (total > 0) "${formatSize(ctx, used)} used of ${formatSize(ctx, total)}" else "Usage unavailable", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item { SectionTitle("Quick access") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp)) {
                    items(QUICK) { q ->
                        AssistChip(
                            onClick = { picker.launch(DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", q.docId)) },
                            label = { Text(q.label) }, leadingIcon = { Icon(q.icon, null) }, modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }
                Text("Android asks you to grant each folder once. The Download folder itself cannot be granted on Android 11+; pick a subfolder.", Modifier.padding(16.dp, 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (favs.isNotEmpty()) {
                item { SectionTitle("Pinned") }
                items(favs, key = { it.key }) { f ->
                    ListItem(Modifier.clickable { onOpen(f.fsId, f.dirId, f.title) }, headlineContent = { Text(f.title) }, supportingContent = { Text(if (f.fsId == FS_LOCAL) "Phone" else "Network") }, leadingContent = { Icon(Icons.Default.PushPin, null) })
                }
            }
            item { SectionTitle("Network") }
            if (servers.isEmpty()) item { Text("No servers yet. Tap Connect to add an SMB share.", Modifier.padding(16.dp, 0.dp)) }
            items(servers, key = { it.id }) { s ->
                ListItem(Modifier.clickable { onOpen(smbFsId(s.id), "", s.nickname) }, headlineContent = { Text(s.nickname) }, supportingContent = { Text("${s.host}/${s.share}") }, leadingContent = { Icon(Icons.Default.Dns, null) })
            }
            item { SectionTitle("Recent transfers") }
            if (jobs.isEmpty()) item { Text("Nothing transferred yet.", Modifier.padding(16.dp, 0.dp)) }
            items(jobs.take(4), key = { it.id }) { j ->
                ListItem(Modifier.clickable(onClick = onTransfers), headlineContent = { Text(j.title) }, supportingContent = { Text("${j.state.name.lowercase().replace('_', ' ')} → ${j.destLabel}") },
                    leadingContent = { Icon(if (j.state == JobState.COMPLETED) Icons.Default.CheckCircle else Icons.Default.SwapHoriz, null) })
            }
        }
    }
}
