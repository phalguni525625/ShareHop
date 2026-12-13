package app.sharehop.ui.browser

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.sharehop.core.fs.FileSystem
import app.sharehop.core.fs.FileSystemProvider
import app.sharehop.core.fs.list
import app.sharehop.core.model.FsEntry
import app.sharehop.core.model.toFsException
import app.sharehop.core.util.EntrySorting
import app.sharehop.core.zip.ZipOps
import app.sharehop.data.db.FavoriteDao
import app.sharehop.data.db.FavoriteEntity
import app.sharehop.data.fs.Clipboard
import app.sharehop.data.fs.ClipboardContent
import app.sharehop.data.fs.FS_LOCAL
import app.sharehop.data.fs.LocalRoots
import app.sharehop.data.fs.SafFileSystem
import app.sharehop.data.settings.AppSettings
import app.sharehop.data.settings.SettingsRepository
import app.sharehop.data.transfer.TransferManager
import app.sharehop.data.transfer.TransferRequest
import app.sharehop.transfer.TransferMode
import app.sharehop.ui.common.explain
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

data class BrowserState(
    val loading: Boolean = true,
    val error: String? = null,
    val entries: List<FsEntry> = emptyList(),
    val selection: Set<String> = emptySet(),
    val query: String = "",
    val deepResults: List<FsEntry>? = null,
    val deepRunning: Boolean = false,
    val isFavorite: Boolean = false,
    val busy: String? = null,
    val settings: AppSettings = AppSettings(),
)

sealed interface BrowserEvent {
    data class Message(val text: String) : BrowserEvent
    data class OpenFile(val uri: Uri, val mime: String) : BrowserEvent
    data class Details(val entry: FsEntry, val path: String, val folderBytes: Long?) : BrowserEvent
}

@HiltViewModel
class BrowserViewModel @Inject constructor(
    handle: SavedStateHandle,
    @ApplicationContext private val ctx: Context,
    private val provider: FileSystemProvider,
    private val settingsRepo: SettingsRepository,
    private val clipboard: Clipboard,
    private val transfers: TransferManager,
    private val favorites: FavoriteDao,
    private val saf: SafFileSystem,
    private val roots: LocalRoots,
) : ViewModel() {
    val fsId: String = handle.get<String>("fs").orEmpty()
    val dirId: String = decodeArg(handle.get<String>("dir").orEmpty())
    val title: String = decodeArg(handle.get<String>("title").orEmpty())
    private val favKey = "$fsId|$dirId"

    private val raw = MutableStateFlow<List<FsEntry>>(emptyList())
    private val loading = MutableStateFlow(true)
    private val error = MutableStateFlow<String?>(null)
    private val selection = MutableStateFlow<Set<String>>(emptySet())
    private val query = MutableStateFlow("")
    private val deep = MutableStateFlow<List<FsEntry>?>(null)
    private val deepRunning = MutableStateFlow(false)
    private val busy = MutableStateFlow<String?>(null)
    private val events = Channel<BrowserEvent>(Channel.BUFFERED)
    val eventFlow = events.receiveAsFlow()
    val clip = clipboard.content
    private var loadJob: Job? = null
    private var deepJob: Job? = null

    private val base = combine(raw, loading, error, selection, query) { r, l, e, s, q -> arrayOf<Any?>(r, l, e, s, q) }
    private val extra = combine(deep, deepRunning, favorites.observeAll(), busy) { d, dr, f, b -> arrayOf<Any?>(d, dr, f, b) }
    val state: StateFlow<BrowserState> = combine(base, settingsRepo.settings, extra) { a, settings, x ->
        @Suppress("UNCHECKED_CAST")
        val list = a[0] as List<FsEntry>
        val q = a[4] as String
        @Suppress("UNCHECKED_CAST")
        val favs = x[2] as List<FavoriteEntity>
        BrowserState(
            loading = a[1] as Boolean, error = a[2] as String?,
            entries = EntrySorting.apply(list, settings.sort, settings.showHidden, q),
            selection = a[3] as Set<String>, query = q, deepResults = x[0] as List<FsEntry>?, deepRunning = x[1] as Boolean,
            isFavorite = favs.any { it.key == favKey }, busy = x[3] as String?, settings = settings,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BrowserState())

    private suspend fun fs(): FileSystem = provider.get(fsId)
    private fun say(text: String) { events.trySend(BrowserEvent.Message(text)) }
    private fun fail(t: Throwable) = say(explain(if (t is CancellationException) t else t.toFsException()))

    init { load() }

    fun load() {
        loadJob?.cancel()
        raw.value = emptyList(); loading.value = true; error.value = null; selection.value = emptySet()
        loadJob = viewModelScope.launch {
            try {
                fs().listFlow(dirId).collect { chunk -> raw.update { it + chunk } }
            } catch (e: CancellationException) { throw e } catch (t: Throwable) { error.value = explain(t.toFsException()) }
            loading.value = false
        }
    }

    // ---- selection / search ----
    fun toggle(id: String) = selection.update { if (id in it) it - id else it + id }
    fun selectAll() { selection.value = state.value.entries.map { it.id }.toSet() }
    fun clearSelection() { selection.value = emptySet() }
    fun setQuery(q: String) { query.value = q; if (q.isEmpty()) stopDeepSearch() }
    private fun selected(): List<FsEntry> = raw.value.filter { it.id in selection.value }

    /** Recursive search below this folder. Incremental, cancellable and capped. The UI asks for consent on network shares. */
    fun startDeepSearch() {
        val q = query.value.trim(); if (q.isEmpty()) return
        deepJob?.cancel(); deep.value = emptyList(); deepRunning.value = true
        deepJob = viewModelScope.launch {
            try {
                val fs = fs(); val queue = ArrayDeque(listOf(dirId)); var visited = 0
                while (queue.isNotEmpty() && (deep.value?.size ?: 0) < 500 && visited < 5_000) {
                    val dir = queue.removeFirst(); visited++
                    fs.listFlow(dir).collect { chunk ->
                        val hits = chunk.filter { it.name.contains(q, ignoreCase = true) }
                        if (hits.isNotEmpty()) deep.update { (it ?: emptyList()) + hits }
                        chunk.filter { it.isDirectory && !it.isSymlink }.forEach { queue.addLast(it.id) }
                    }
                }
            } catch (e: CancellationException) { throw e } catch (t: Throwable) { fail(t) }
            deepRunning.value = false
        }
    }
    fun stopDeepSearch() { deepJob?.cancel(); deep.value = null; deepRunning.value = false }

    // ---- clipboard & transfers ----
    fun copy() = stage(TransferMode.COPY)
    fun cut() = stage(TransferMode.MOVE)
    private fun stage(mode: TransferMode) {
        val sel = selected(); if (sel.isEmpty()) return
        clipboard.set(ClipboardContent(fsId, dirId, sel, mode)); clearSelection()
        say(if (mode == TransferMode.COPY) "Copied ${sel.size} — open a destination and tap Paste" else "Cut ${sel.size} — open a destination and tap Paste")
    }

    fun paste() = viewModelScope.launch {
        val c = clipboard.content.value ?: return@launch
        transfers.enqueue(TransferRequest(
            title = "${if (c.mode == TransferMode.COPY) "Copy" else "Move"} ${c.entries.size} item(s)", mode = c.mode,
            srcFsId = c.fsId, srcParentId = c.parentId, entries = c.entries, destFsId = fsId, destDirId = dirId, destLabel = title,
        ))
        clipboard.clear(); say("Transfer started — see the Transfers tab")
    }
    fun clearClipboard() = clipboard.clear()

    /** Phone → this folder, using the system file picker. */
    fun uploadPicked(uris: List<Uri>) = viewModelScope.launch {
        val entries = uris.mapNotNull { u ->
            runCatching { ctx.contentResolver.takePersistableUriPermission(u, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            saf.stat(u.toString())
        }
        if (entries.isEmpty()) { say("Could not read the selected files"); return@launch }
        transfers.enqueue(TransferRequest("Upload ${entries.size} file(s)", TransferMode.COPY, FS_LOCAL, "", entries, fsId, dirId, title))
        say("Transfer started")
    }

    fun uploadFolder(tree: Uri) = viewModelScope.launch {
        runCatching { ctx.contentResolver.takePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val root = saf.stat(roots.rootUri(tree).toString()) ?: return@launch say("Could not read that folder")
        transfers.enqueue(TransferRequest("Upload folder ${root.name}", TransferMode.COPY, FS_LOCAL, "", listOf(root), fsId, dirId, title))
        say("Transfer started")
    }

    /** Selection → a phone folder chosen with the system picker. */
    fun downloadTo(tree: Uri) = viewModelScope.launch {
        val sel = selected(); if (sel.isEmpty()) return@launch
        runCatching { ctx.contentResolver.takePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        val dest = roots.rootUri(tree).toString()
        transfers.enqueue(TransferRequest("Download ${sel.size} item(s)", TransferMode.COPY, fsId, dirId, sel, FS_LOCAL, dest, "Phone"))
        clearSelection(); say("Download started")
    }

    // ---- file operations ----
    private fun runOp(label: String, block: suspend () -> Unit) = viewModelScope.launch {
        busy.value = label
        try { block() } catch (e: CancellationException) { throw e } catch (t: Throwable) { fail(t) } finally { busy.value = null }
        load()
    }

    fun delete() { val sel = selected(); runOp("Deleting…") { val fs = fs(); sel.forEach { fs.delete(it.id) } } }
    fun rename(e: FsEntry, name: String) = runOp("Renaming…") { fs().rename(e.id, name.trim()) }
    fun newFolder(name: String) = runOp("Creating folder…") { fs().createDirectory(dirId, name.trim()) }

    fun zipSelection() {
        val sel = selected(); if (sel.isEmpty()) return
        val name = (if (sel.size == 1) sel[0].name else title.ifEmpty { "archive" }) + ".zip"
        runOp("Creating ZIP…") { val f = fs(); ZipOps.createZip(f, sel, f, dirId, name) }
    }
    fun extract(e: FsEntry) = runOp("Extracting…") { val f = fs(); ZipOps.extractZip(f, e, f, dirId) }

    fun toggleFavorite() = viewModelScope.launch {
        if (state.value.isFavorite) favorites.delete(favKey) else favorites.upsert(FavoriteEntity(favKey, fsId, dirId, title.ifEmpty { "Folder" }, System.currentTimeMillis()))
    }

    fun showDetails(e: FsEntry) = viewModelScope.launch {
        val f = fs()
        var folder: Long? = null
        if (e.isDirectory) try {
            var total = 0L; val q = ArrayDeque(listOf(e.id))
            while (q.isNotEmpty()) f.list(q.removeFirst()).forEach { if (it.isDirectory && !it.isSymlink) q.addLast(it.id) else total += maxOf(it.size, 0) }
            folder = total
        } catch (c: CancellationException) { throw c } catch (_: Exception) { folder = null }
        events.trySend(BrowserEvent.Details(e, f.displayPath(e.id), folder))
    }

    /** Local files open in place; remote files are copied to the cache first (cleared on next app start). */
    fun open(e: FsEntry) = viewModelScope.launch {
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(e.name.substringAfterLast('.', "").lowercase()) ?: "*/*"
        if (fsId == FS_LOCAL) { events.trySend(BrowserEvent.OpenFile(Uri.parse(e.id), mime)); return@launch }
        busy.value = "Downloading to open…"
        try {
            val out = File(ctx.cacheDir, "open").apply { mkdirs() }.let { File(it, e.name.replace('/', '_')) }
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                fs().openRead(e.id).use { i -> out.outputStream().use { o -> i.copyTo(o, 128 * 1024) } }
            }
            events.trySend(BrowserEvent.OpenFile(FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", out), mime))
        } catch (c: CancellationException) { throw c } catch (t: Throwable) { fail(t) } finally { busy.value = null }
    }

    fun shareUri(e: FsEntry): Uri? = if (fsId == FS_LOCAL) Uri.parse(e.id) else null
    fun selectedEntries() = selected()
    fun settings(update: (AppSettings) -> AppSettings) = viewModelScope.launch { settingsRepo.update(update) }
}

fun encodeArg(s: String): String = "i" + Uri.encode(s)
fun decodeArg(s: String): String = if (s.startsWith("i")) s.substring(1) else s
