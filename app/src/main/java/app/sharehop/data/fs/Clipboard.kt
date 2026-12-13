package app.sharehop.data.fs

import app.sharehop.core.model.FsEntry
import app.sharehop.transfer.TransferMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class ClipboardContent(val fsId: String, val parentId: String, val entries: List<FsEntry>, val mode: TransferMode)

/** Copy/move queue shared between browsers: select, "Copy" or "Move", navigate anywhere, "Paste here". */
@Singleton
class Clipboard @Inject constructor() {
    private val _content = MutableStateFlow<ClipboardContent?>(null)
    val content: StateFlow<ClipboardContent?> = _content
    fun set(c: ClipboardContent) { _content.value = c }
    fun clear() { _content.value = null }
}
