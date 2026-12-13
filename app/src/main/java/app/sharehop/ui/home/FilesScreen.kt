package app.sharehop.ui.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.sharehop.core.model.FsEntry
import app.sharehop.data.fs.FS_LOCAL
import app.sharehop.data.fs.LocalRoots
import app.sharehop.ui.common.EmptyState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class FilesViewModel @Inject constructor(private val roots: LocalRoots) : ViewModel() {
    val list = roots.roots
    init { refresh() }
    fun refresh() { viewModelScope.launch { roots.refresh() } }
    fun add(tree: android.net.Uri, then: (FsEntry) -> Unit) { viewModelScope.launch { roots.add(tree)?.let(then) } }
    fun remove(e: FsEntry) { viewModelScope.launch { roots.remove(e) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(onOpen: (fsId: String, dirId: String, title: String) -> Unit, vm: FilesViewModel = hiltViewModel()) {
    val roots by vm.list.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.add(uri) { onOpen(FS_LOCAL, it.id, it.name) }
    }
    Scaffold(
        topBar = { TopAppBar(title = { Text("Files") }) },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { picker.launch(null) }, icon = { Icon(Icons.Default.CreateNewFolder, null) }, text = { Text("Add folder") }) },
    ) { pad ->
        if (roots.isEmpty()) EmptyState(Icons.Default.FolderOpen, "No folders added yet", "Android only lets apps read folders you choose. Add a folder (or an SD card) to browse and transfer its files.", Modifier.padding(pad))
        else LazyColumn(Modifier.padding(pad)) {
            items(roots, key = { it.id }) { r ->
                ListItem(
                    Modifier.clickable { onOpen(FS_LOCAL, r.id, r.name) }, headlineContent = { Text(r.name) }, leadingContent = { Icon(Icons.Default.Folder, null) },
                    trailingContent = { IconButton(onClick = { vm.remove(r) }) { Icon(Icons.Default.LinkOff, "Remove access to ${r.name}") } },
                )
            }
        }
    }
}
