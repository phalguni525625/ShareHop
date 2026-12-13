package app.sharehop.core

import app.sharehop.core.fs.DocumentProvider
import app.sharehop.core.fs.JavaFileSystem
import app.sharehop.core.fs.NewDocument
import app.sharehop.core.fs.PartFiles
import app.sharehop.core.fs.StagedWrite
import app.sharehop.core.model.FsEntry
import app.sharehop.core.model.FsException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

/** In-memory document provider with switchable limitations (no rename, failing rename/delete, lossy writes). */
class FakeDocs : DocumentProvider {
    class Doc(var name: String, val dir: String) {
        val buf = ByteArrayOutputStream()
        val text get() = buf.toString(Charsets.UTF_8)
    }
    val docs = LinkedHashMap<String, Doc>()
    private var next = 1
    var renameSupported = true
    var failRename: (id: String, newName: String) -> Boolean = { _, _ -> false }
    var failDelete: (id: String) -> Boolean = { false }
    var renameDelayMs = 0L
    var dropLastByte = false

    fun put(dir: String, name: String, content: String): String {
        val id = "doc${next++}"; docs[id] = Doc(name, dir).also { it.buf.write(content.toByteArray()) }; return id
    }
    fun names() = docs.values.map { it.name }.sorted()
    fun byName(name: String) = docs.values.single { it.name == name }
    private fun entry(id: String, d: Doc) = FsEntry(id, d.name, false, d.buf.size().toLong())

    override suspend fun find(dirId: String, name: String) = docs.entries.firstOrNull { it.value.dir == dirId && it.value.name == name }?.let { entry(it.key, it.value) }
    override suspend fun stat(id: String) = docs[id]?.let { entry(id, it) }
    override suspend fun create(dirId: String, name: String): NewDocument {
        val id = "doc${next++}"; val d = Doc(name, dirId); docs[id] = d
        val sink = object : OutputStream() {
            private var pending: Int? = null
            override fun write(b: Int) = d.buf.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) { d.buf.write(b, off, if (dropLastByte && len > 0) len - 1 else len) }
        }
        return NewDocument(id, sink)
    }
    override suspend fun rename(id: String, newName: String): String? {
        if (!renameSupported || failRename(id, newName)) return null
        if (renameDelayMs > 0) delay(renameDelayMs)
        val d = docs[id] ?: return null
        if (docs.values.any { it !== d && it.dir == d.dir && it.name == newName }) throw FsException.AlreadyExists(newName)
        d.name = newName; return id
    }
    override suspend fun delete(id: String): Boolean { if (failDelete(id)) return false; return docs.remove(id) != null }
    override suspend fun canRename(id: String) = renameSupported
}

class StagedWriteTest {
    private val dir = "D"
    private fun docs() = FakeDocs()
    private suspend fun write(p: FakeDocs, name: String, overwrite: Boolean, text: String) =
        StagedWrite.begin(p, dir, name, overwrite).also { it.output.write(text.toByteArray()) }

    @Test fun newFileIsWrittenDirectlyAndAbortRemovesPartial() = runBlocking {
        val p = docs()
        val s = write(p, "a.txt", false, "hello"); s.commit()
        assertEquals("hello", p.byName("a.txt").text)
        val s2 = write(p, "b.txt", false, "partial"); s2.abort(false)
        assertEquals(listOf("a.txt"), p.names())
    }

    @Test fun existingNameWithoutOverwriteIsRejected() = runBlocking {
        val p = docs(); p.put(dir, "a.txt", "old")
        try { StagedWrite.begin(p, dir, "a.txt", false); fail() } catch (_: FsException.AlreadyExists) {}
        assertEquals("old", p.byName("a.txt").text)
    }

    @Test fun successfulReplacementLeavesExactlyOneFileWithNewContent() = runBlocking {
        val p = docs(); p.put(dir, "a.txt", "old")
        val s = write(p, "a.txt", true, "new content"); s.commit()
        assertEquals(listOf("a.txt"), p.names()); assertEquals("new content", p.byName("a.txt").text)
    }

    @Test fun providerWithoutRenameFailsFastAndTouchesNothing() = runBlocking {
        val p = docs().apply { renameSupported = false }; p.put(dir, "a.txt", "old")
        try { StagedWrite.begin(p, dir, "a.txt", true); fail("must refuse") } catch (e: FsException.Unsupported) { assertTrue(e.message!!.contains("Nothing was changed")) }
        assertEquals(listOf("a.txt"), p.names()); assertEquals("old", p.byName("a.txt").text)
    }

    @Test fun newFilesStillWorkWhenProviderCannotRename() = runBlocking {
        val p = docs().apply { renameSupported = false }
        write(p, "n.txt", false, "x").commit()
        assertEquals("x", p.byName("n.txt").text)
    }

    @Test fun tempDocumentThatCannotBeRenamedIsRemovedAndOriginalKept() = runBlocking {
        val inner = docs(); inner.put(dir, "a.txt", "old")
        val limited = object : DocumentProvider by inner {
            override suspend fun canRename(id: String) = inner.docs[id]?.name == "a.txt"   // only the existing file advertises rename
        }
        try { StagedWrite.begin(limited, dir, "a.txt", true); fail() } catch (_: FsException.Unsupported) {}
        assertEquals(listOf("a.txt"), inner.names()); assertEquals("old", inner.byName("a.txt").text)
    }

    @Test fun failureMovingOriginalToBackupChangesNothing() = runBlocking {
        val p = docs(); p.put(dir, "a.txt", "old")
        val s = write(p, "a.txt", true, "new")
        p.failRename = { _, newName -> newName.contains("sharehop-old") }
        try { s.commit(); fail() } catch (_: FsException.Unsupported) {}
        s.abort(false)
        assertEquals(listOf("a.txt"), p.names()); assertEquals("old", p.byName("a.txt").text)
    }

    @Test fun failureMovingNewFileIntoPlaceRestoresOriginal() = runBlocking {
        val p = docs(); p.put(dir, "a.txt", "old")
        val s = write(p, "a.txt", true, "new")
        val tempId = p.docs.entries.first { PartFiles.isTempFor("a.txt", it.value.name) }.key
        p.failRename = { id, _ -> id == tempId }
        try { s.commit(); fail() } catch (e: FsException.Unsupported) { assertTrue(e.message!!.contains("restored")) }
        s.abort(false)
        assertEquals(listOf("a.txt"), p.names()); assertEquals("old", p.byName("a.txt").text)
    }

    @Test fun ifRollbackAlsoFailsBothFilesArePreservedAndNothingIsDeleted() = runBlocking {
        val p = docs(); val oldId = p.put(dir, "a.txt", "old")
        val s = write(p, "a.txt", true, "new")
        val tempId = p.docs.entries.first { PartFiles.isTempFor("a.txt", it.value.name) }.key
        p.failRename = { id, newName -> id == tempId || (id == oldId && newName == "a.txt") }
        try { s.commit(); fail() } catch (e: FsException.ReplaceIncomplete) { assertTrue(e.message!!.contains("original")) }
        s.abort(false)                                         // the engine calls abort after a failure: it must not delete either copy
        val texts = p.docs.values.map { it.text }.sorted()
        assertEquals(listOf("new", "old"), texts)
    }

    @Test fun failedBackupDeletionStillSucceedsAndKeepsBackup() = runBlocking {
        val p = docs(); p.put(dir, "a.txt", "old")
        val s = write(p, "a.txt", true, "new")
        p.failDelete = { id -> p.docs[id]?.name?.contains("sharehop-old") == true }
        s.commit()
        assertEquals("new", p.byName("a.txt").text)
        assertEquals(2, p.docs.size)
    }

    @Test fun shortWriteIsDetectedAndOriginalSurvives() = runBlocking {
        val p = docs(); p.put(dir, "a.txt", "old")
        p.dropLastByte = true
        val s = write(p, "a.txt", true, "new content")
        try { s.commit(); fail() } catch (_: FsException.Verification) {}
        s.abort(false)
        assertEquals(listOf("a.txt"), p.names()); assertEquals("old", p.byName("a.txt").text)
    }

    @Test fun cancelledTransferNeverTouchesOriginal() = runBlocking {
        val p = docs(); p.put(dir, "a.txt", "old")
        val s = write(p, "a.txt", true, "half-writ")
        s.abort(false)                                          // what the engine does on cancel
        assertEquals(listOf("a.txt"), p.names()); assertEquals("old", p.byName("a.txt").text)
    }

    @Test fun cancellationDuringCommitCannotLeaveAHalfReplacedState() = runBlocking {
        val p = docs().apply { renameDelayMs = 80 }; p.put(dir, "a.txt", "old")
        val s = write(p, "a.txt", true, "new")
        val job = launch(Dispatchers.Default) { s.commit() }
        delay(30); job.cancel(); job.join()
        assertEquals(listOf("a.txt"), p.names()); assertEquals("new", p.byName("a.txt").text)
    }
}

class PartFilesAndReplaceTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun usersOwnPartFileIsNeverTouched() = runBlocking {
        val fs = JavaFileSystem(); val dir = tmp.newFolder().absolutePath
        File(dir, "report.pdf.part").writeText("user data")
        val s = fs.beginWrite(dir, "report.pdf", false, 3); s.output.write(1); s.abort(false)
        fs.discardPartial(dir, "report.pdf")
        assertEquals("user data", File(dir, "report.pdf.part").readText())
    }

    @Test fun javaOverwriteKeepsOldContentUntilCommit() = runBlocking {
        val fs = JavaFileSystem(); val dir = tmp.newFolder().absolutePath
        File(dir, "f.txt").writeText("old")
        val s = fs.beginWrite(dir, "f.txt", true, 3); s.output.write("new".toByteArray())
        assertEquals("old", File(dir, "f.txt").readText())
        s.abort(false); assertEquals("old", File(dir, "f.txt").readText())
        val s2 = fs.beginWrite(dir, "f.txt", true, 3); s2.output.write("new".toByteArray()); s2.commit()
        assertEquals("new", File(dir, "f.txt").readText())
        assertTrue(File(dir).list()!!.none { it.contains("sharehop-part") })
    }

    @Test fun discardPartialRemovesOnlyTheTempFile() = runBlocking {
        val fs = JavaFileSystem(); val dir = tmp.newFolder().absolutePath
        File(dir, "f.txt").writeText("final")
        val s = fs.beginWrite(dir, "f.txt", true, 1); s.output.write(1); s.abort(keepPartial = true)
        assertTrue(File(dir).list()!!.any { it.contains("sharehop-part") })
        fs.discardPartial(dir, "f.txt")
        assertEquals(listOf("f.txt"), File(dir).list()!!.toList())
    }
}
