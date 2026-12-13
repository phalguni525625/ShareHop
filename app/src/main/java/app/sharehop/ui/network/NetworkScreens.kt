package app.sharehop.ui.network

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.sharehop.core.model.toFsException
import app.sharehop.data.NetworkMonitor
import app.sharehop.data.fs.AppFileSystemProvider
import app.sharehop.data.fs.smbFsId
import app.sharehop.data.servers.SavedServer
import app.sharehop.data.servers.ServerInput
import app.sharehop.data.servers.ServerRepository
import app.sharehop.data.servers.ServerValidation
import app.sharehop.smb.SmbFileSystem
import app.sharehop.smb.SmbLimitations
import app.sharehop.ui.common.EmptyState
import app.sharehop.ui.common.explain
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class NetworkViewModel @Inject constructor(
    private val repo: ServerRepository, private val fs: AppFileSystemProvider, monitor: NetworkMonitor,
) : ViewModel() {
    val servers = repo.observe()
    val online = monitor.online
    private val _status = MutableStateFlow<Map<Long, String>>(emptyMap())
    val status: StateFlow<Map<Long, String>> = _status

    fun test(s: SavedServer) = viewModelScope.launch {
        _status.value = _status.value + (s.id to "Testing…")
        val msg = try { (fs.get(smbFsId(s.id)) as SmbFileSystem).testConnection(); "Connected" }
        catch (e: CancellationException) { throw e } catch (t: Throwable) { explain(t.toFsException()) }
        _status.value = _status.value + (s.id to msg)
    }
    fun delete(s: SavedServer) = viewModelScope.launch { repo.delete(s.id); fs.invalidate(s.id) }   // invalidate() is a suspend call: network close runs on IO
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkScreen(onOpen: (fsId: String, dirId: String, title: String) -> Unit, onEdit: (Long) -> Unit, vm: NetworkViewModel = hiltViewModel()) {
    val servers by vm.servers.collectAsStateWithLifecycle(emptyList())
    val online by vm.online.collectAsStateWithLifecycle(true)
    val status by vm.status.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf<SavedServer?>(null) }
    Scaffold(
        topBar = { TopAppBar(title = { Text("Network") }) },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { onEdit(0) }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Add server") }) },
    ) { pad ->
        Column(Modifier.padding(pad)) {
            if (!online) Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) { Text("Offline — connect to Wi-Fi to reach your servers.", Modifier.padding(12.dp)) }
            if (servers.isEmpty()) EmptyState(Icons.Default.Dns, "No saved servers", "Add the address of a PC, NAS or router share, e.g. 192.168.1.100.")
            else LazyColumn {
                items(servers, key = { it.id }) { s ->
                    var menu by remember { mutableStateOf(false) }
                    ListItem(
                        Modifier.clickable { onOpen(smbFsId(s.id), "", s.nickname) },
                        leadingContent = { Icon(Icons.Default.Dns, null) },
                        headlineContent = { Text(s.nickname) },
                        supportingContent = { Text("${s.host}${if (s.port != 445) ":${s.port}" else ""}/${s.share}" + (status[s.id]?.let { "\n$it" } ?: "")) },
                        trailingContent = {
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Actions for ${s.nickname}") }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(onClick = { menu = false; vm.test(s) }) { Text("Test connection") }
                                    DropdownMenuItem(onClick = { menu = false; onEdit(s.id) }) { Text("Edit") }
                                    DropdownMenuItem(onClick = { menu = false; confirm = s }) { Text("Delete") }
                                }
                            }
                        },
                    )
                }
            }
        }
    }
    confirm?.let { s ->
        AlertDialog(
            onDismissRequest = { confirm = null }, title = { Text("Delete ${s.nickname}?") }, text = { Text("The saved connection and its password are removed from this phone. Nothing is deleted on the server.") },
            confirmButton = { TextButton(onClick = { vm.delete(s); confirm = null }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@HiltViewModel
class ServerEditViewModel @Inject constructor(handle: SavedStateHandle, private val repo: ServerRepository, private val fs: AppFileSystemProvider) : ViewModel() {
    val id: Long = handle.get<Long>("id") ?: 0L
    val existing = MutableStateFlow<SavedServer?>(null)
    val testResult = MutableStateFlow<String?>(null)
    val saving = MutableStateFlow(false)
    init { if (id != 0L) viewModelScope.launch { existing.value = repo.get(id) } }

    fun test(i: ServerInput) = viewModelScope.launch {
        ServerValidation.validate(i)?.let { testResult.value = it; return@launch }
        testResult.value = "Testing…"
        val cfg = app.sharehop.smb.SmbServerConfig(i.host.trim(), i.share.trim().trim('/'), i.port, i.domain?.ifBlank { null }, i.username.trim(), i.requireEncryption, 15)
        val pw = i.password ?: if (id != 0L) String(repo.credentials(id).password) else ""
        val tmp = SmbFileSystem(cfg, app.sharehop.smb.SmbCredentials(pw.toCharArray()))
        testResult.value = try { tmp.testConnection(); "Connected successfully" } catch (e: CancellationException) { throw e } catch (t: Throwable) { explain(t.toFsException()) } finally { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { tmp.close() } }
    }

    fun save(i: ServerInput, done: () -> Unit) = viewModelScope.launch {
        val err = ServerValidation.validate(i)
        if (err != null) { testResult.value = err; return@launch }
        saving.value = true
        repo.save(i.copy(id = id)); fs.invalidate(id); saving.value = false; done()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerEditScreen(onDone: () -> Unit, vm: ServerEditViewModel = hiltViewModel()) {
    val ex by vm.existing.collectAsStateWithLifecycle()
    val result by vm.testResult.collectAsStateWithLifecycle()
    key(ex?.id) {
        var nick by remember { mutableStateOf(ex?.nickname ?: "") }
        var host by remember { mutableStateOf(ex?.host ?: "") }
        var port by remember { mutableStateOf((ex?.port ?: 445).toString()) }
        var share by remember { mutableStateOf(ex?.share ?: "") }
        var domain by remember { mutableStateOf(ex?.domain ?: "") }
        var user by remember { mutableStateOf(ex?.username ?: "") }
        var pass by remember { mutableStateOf("") }
        var enc by remember { mutableStateOf(ex?.requireEncryption ?: false) }
        fun input() = ServerInput(vm.id, nick, host, port.toIntOrNull() ?: 0, share, domain, user, if (pass.isEmpty() && ex?.hasPassword == true) null else pass, enc)
        Scaffold(topBar = { TopAppBar(title = { Text(if (vm.id == 0L) "Add server" else "Edit server") }, navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) }) { pad ->
            Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(nick, { nick = it }, label = { Text("Nickname (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(host, { host = it }, label = { Text("Host or IP address") }, placeholder = { Text("192.168.1.100") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(share, { share = it }, label = { Text("Share name") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(port, { port = it.filter(Char::isDigit) }, label = { Text("Port") }, singleLine = true, modifier = Modifier.width(96.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                OutlinedTextField(user, { user = it }, label = { Text("User name (empty = guest)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(pass, { pass = it }, label = { Text(if (ex?.hasPassword == true) "Password (unchanged)" else "Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(domain, { domain = it }, label = { Text("Domain / workgroup (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("Require SMB3 encryption", Modifier.weight(1f)); Switch(enc, { enc = it })
                }
                Text(SmbLimitations.AUTH + " " + SmbLimitations.SHARE_LISTING, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                result?.let { Text(it, color = if (it.startsWith("Connected")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.test(input()) }) { Text("Test connection") }
                    Button(onClick = { vm.save(input(), onDone) }) { Text("Save") }
                }
            }
        }
    }
}
