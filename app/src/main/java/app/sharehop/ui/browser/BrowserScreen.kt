package app.sharehop.ui.browser

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.sharehop.core.model.FsEntry
import app.sharehop.core.util.SortField
import app.sharehop.core.util.SortOptions
import app.sharehop.data.fs.FS_LOCAL
import app.sharehop.transfer.TransferMode
import app.sharehop.ui.common.*
import coil.compose.AsyncImage

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun BrowserScreen(onBack: () -> Unit, onOpenDir: (fsId: String, dirId: String, title: String) -> Unit, vm: BrowserViewModel = hiltViewModel()) {
    val ctx = LocalContext.current
    val st by vm.state.collectAsStateWithLifecycle()
    val clip by vm.clip.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    var rename by remember { mutableStateOf<FsEntry?>(null) }
    var newFolder by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<BrowserEvent.Details?>(null) }
    var showSearch by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var fabMenu by remember { mutableStateOf(false) }
    var confirmDeep by remember { mutableStateOf(false) }
    val isRemote = vm.fsId != FS_LOCAL
    val s = st.settings

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) vm.uploadPicked(it) }
    val pickFolderUp = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::uploadFolder) }
    val pickFolderDown = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::downloadTo) }

    LaunchedEffect(Unit) {
        vm.eventFlow.collect { e ->
            when (e) {
                is BrowserEvent.Message -> snack.showSnackbar(e.text)
                is BrowserEvent.Details -> details = e
                is BrowserEvent.OpenFile -> try {
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(e.uri, e.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
                } catch (_: Exception) { snack.showSnackbar("No app can open this file") }
            }
        }
    }

    val selecting = st.selection.isNotEmpty()
    val shown: List<FsEntry> = st.deepResults ?: st.entries
    val onClick: (FsEntry) -> Unit = { e ->
        when {
            selecting -> vm.toggle(e.id)
            e.isDirectory -> onOpenDir(vm.fsId, e.id, e.name)
            else -> vm.open(e)
        }
    }
    val onLong: (FsEntry) -> Unit = { vm.toggle(it.id) }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            if (selecting) {
                TopAppBar(
                    title = { Text("${st.selection.size} selected") },
                    navigationIcon = { IconButton(onClick = vm::clearSelection) { Icon(Icons.Default.Close, "Clear selection") } },
                    actions = {
                        IconButton(onClick = vm::selectAll) { Icon(Icons.Default.SelectAll, "Select all") }
                        IconButton(onClick = vm::copy) { Icon(Icons.Default.ContentCopy, "Copy") }
                        IconButton(onClick = vm::cut) { Icon(Icons.Default.ContentCut, "Move") }
                        var more by remember { mutableStateOf(false) }
                        IconButton(onClick = { more = true }) { Icon(Icons.Default.MoreVert, "More actions") }
                        DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                            val sel = vm.selectedEntries()
                            if (isRemote) DropdownMenuItem(onClick = { more = false; pickFolderDown.launch(null) }) { Text("Download to phone…") }
                            if (sel.size == 1) {
                                DropdownMenuItem(onClick = { more = false; rename = sel[0] }) { Text("Rename") }
                                DropdownMenuItem(onClick = { more = false; vm.showDetails(sel[0]) }) { Text("Details") }
                                if (sel[0].name.endsWith(".zip", true)) DropdownMenuItem(onClick = { more = false; vm.extract(sel[0]); vm.clearSelection() }) { Text("Extract here") }
                                vm.shareUri(sel[0])?.takeIf { !sel[0].isDirectory }?.let { uri ->
                                    DropdownMenuItem(onClick = {
                                        more = false
                                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(sel[0].mimeType ?: "*/*").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
                                    }) { Text("Share") }
                                }
                            }
                            DropdownMenuItem(onClick = { more = false; vm.zipSelection(); vm.clearSelection() }) { Text("Create ZIP") }
                            DropdownMenuItem(onClick = { more = false; confirmDelete = true }) { Text("Delete") }
                        }
                    },
                )
            } else if (showSearch) {
                TopAppBar(
                    title = { TextField(st.query, vm::setQuery, singleLine = true, placeholder = { Text("Search this folder") }, modifier = Modifier.fillMaxWidth()) },
                    navigationIcon = { IconButton(onClick = { showSearch = false; vm.setQuery("") }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close search") } },
                    actions = {
                        IconButton(onClick = { if (isRemote) confirmDeep = true else vm.startDeepSearch() }, enabled = st.query.isNotBlank()) { Icon(Icons.Default.ManageSearch, "Search subfolders too") }
                    },
                )
            } else {
                TopAppBar(
                    title = { Text(vm.title.ifEmpty { "Files" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                    actions = {
                        IconButton(onClick = { showSearch = true }) { Icon(Icons.Default.Search, "Search") }
                        IconButton(onClick = { vm.settings { it.copy(gridView = !it.gridView) } }) { Icon(if (s.gridView) Icons.Default.ViewList else Icons.Default.GridView, if (s.gridView) "List view" else "Grid view") }
                        IconButton(onClick = { sortMenu = true }) { Icon(Icons.Default.Sort, "Sort and filter") }
                        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            SortField.values().forEach { f ->
                                DropdownMenuItem(onClick = { vm.settings { it.copy(sort = SortOptions(f, it.sort.ascending)) }; sortMenu = false }) { Text("Sort by ${f.name.lowercase()}" + if (s.sort.field == f) "  ✓" else "") }
                            }
                            DropdownMenuItem(onClick = { vm.settings { it.copy(sort = it.sort.copy(ascending = !it.sort.ascending)) }; sortMenu = false }) { Text(if (s.sort.ascending) "Ascending  ✓" else "Descending  ✓") }
                            DropdownMenuItem(onClick = { vm.settings { it.copy(showHidden = !it.showHidden) }; sortMenu = false }) { Text(if (s.showHidden) "Hide hidden files" else "Show hidden files") }
                            DropdownMenuItem(onClick = { vm.toggleFavorite(); sortMenu = false }) { Text(if (st.isFavorite) "Unpin this folder" else "Pin this folder") }
                            DropdownMenuItem(onClick = { vm.load(); sortMenu = false }) { Text("Refresh") }
                        }
                    },
                )
            }
        },
        bottomBar = {
            clip?.let { c ->
                Surface(tonalElevation = 3.dp) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).navigationBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
                        Text("${if (c.mode == TransferMode.COPY) "Copy" else "Move"} ${c.entries.size} item(s) here?", Modifier.weight(1f))
                        TextButton(onClick = vm::clearClipboard) { Text("Cancel") }
                        Button(onClick = vm::paste) { Text("Paste here") }
                    }
                }
            }
        },
        floatingActionButton = {
            if (!selecting && !showSearch) Box {
                FloatingActionButton(onClick = { fabMenu = true }) { Icon(Icons.Default.Add, "Add") }
                DropdownMenu(expanded = fabMenu, onDismissRequest = { fabMenu = false }) {
                    DropdownMenuItem(onClick = { fabMenu = false; newFolder = true }) { Text("New folder") }
                    DropdownMenuItem(onClick = { fabMenu = false; pickFiles.launch(arrayOf("*/*")) }) { Text("Add files from phone…") }
                    DropdownMenuItem(onClick = { fabMenu = false; pickFolderUp.launch(null) }) { Text("Add folder from phone…") }
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                st.loading && shown.isEmpty() -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                st.error != null -> EmptyState(Icons.Default.ErrorOutline, "Can't open this folder", st.error) { Button(onClick = vm::load) { Text("Retry") } }
                shown.isEmpty() && !st.deepRunning -> EmptyState(Icons.Default.FolderOpen, if (st.query.isNotEmpty()) "No matches" else "This folder is empty", if (st.query.isEmpty()) "Use + to add files or create a folder." else null)
                s.gridView -> LazyVerticalGrid(GridCells.Adaptive(110.dp), contentPadding = PaddingValues(8.dp)) {
                    gridItems(shown, key = { it.id }) { e -> GridCell(vm.fsId, e, e.id in st.selection, { onClick(e) }, { onLong(e) }) }
                }
                else -> LazyColumn {
                    if (st.deepRunning) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    items(shown, key = { it.id }) { e -> Row1(vm.fsId, e, e.id in st.selection, { onClick(e) }, { onLong(e) }) }
                }
            }
            st.busy?.let { b -> LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter).semantics { contentDescription = b }) }
        }
    }

    rename?.let { e -> NameDialog("Rename", e.name, onDismiss = { rename = null }) { vm.rename(e, it); vm.clearSelection(); rename = null } }
    if (newFolder) NameDialog("New folder", "", onDismiss = { newFolder = false }) { vm.newFolder(it); newFolder = false }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false }, title = { Text("Delete ${st.selection.size} item(s)?") },
        text = { Text("This cannot be undone." + if (isRemote) " The items will be deleted from the server." else "") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; vm.delete() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
    if (confirmDeep) AlertDialog(
        onDismissRequest = { confirmDeep = false }, title = { Text("Search subfolders on the server?") },
        text = { Text("This reads folder listings from the network share and can take a while on large shares. It stops after 500 matches.") },
        confirmButton = { TextButton(onClick = { confirmDeep = false; vm.startDeepSearch() }) { Text("Search") } },
        dismissButton = { TextButton(onClick = { confirmDeep = false }) { Text("Cancel") } },
    )
    details?.let { d ->
        AlertDialog(
            onDismissRequest = { details = null }, confirmButton = { TextButton(onClick = { details = null }) { Text("Close") } }, title = { Text(d.entry.name) },
            text = {
                Column {
                    Text("Location: ${d.path}")
                    if (d.entry.isDirectory) Text("Size: ${d.folderBytes?.let { formatSize(ctx, it) } ?: "unknown"}") else Text("Size: ${formatSize(ctx, d.entry.size)}")
                    if (d.entry.modifiedMillis > 0) Text("Modified: ${formatDate(d.entry.modifiedMillis)}")
                    d.entry.mimeType?.let { Text("Type: $it") }
                    if (!d.entry.canWrite) Text("Read-only")
                }
            },
        )
    }
}

@Composable
private fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(onClick = { onOk(text) }, enabled = text.isNotBlank()) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Thumb(fsId: String, e: FsEntry, size: Int) {
    val isImage = fsId == FS_LOCAL && !e.isDirectory && e.name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")
    if (isImage) AsyncImage(e.id, null, Modifier.size(size.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
    else Icon(iconFor(e), null, Modifier.size((size * 0.7).dp), tint = if (e.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Row1(fsId: String, e: FsEntry, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    val ctx = LocalContext.current
    ListItem(
        modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLong),
        colors = ListItemDefaults.colors(containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface),
        leadingContent = { Box(Modifier.size(44.dp), Alignment.Center) { if (selected) Icon(Icons.Default.CheckCircle, "Selected") else Thumb(fsId, e, 44) } },
        headlineContent = { Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(listOf(if (e.isDirectory) "" else formatSize(ctx, e.size), formatDate(e.modifiedMillis)).filter { it.isNotEmpty() }.joinToString(" · ")) },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GridCell(fsId: String, e: FsEntry, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    Card(
        Modifier.padding(4.dp).combinedClickable(onClick = onClick, onLongClick = onLong),
        colors = CardDefaults.cardColors(containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(8.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Thumb(fsId, e, 72)
            Text(e.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        }
    }
}
