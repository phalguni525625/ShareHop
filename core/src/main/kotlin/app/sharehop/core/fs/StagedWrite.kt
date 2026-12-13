package app.sharehop.core.fs

import app.sharehop.core.model.FsEntry
import app.sharehop.core.model.FsException
import app.sharehop.core.model.toFsException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

/** Low-level document operations of a provider that cannot append and may not support rename (Android SAF). */
interface DocumentProvider {
    suspend fun find(dirId: String, name: String): FsEntry?
    suspend fun stat(id: String): FsEntry?
    /** Creates an empty document and opens it for writing. Throws [FsException] on failure. */
    suspend fun create(dirId: String, name: String): NewDocument
    /** Renames and returns the new id, or null if the provider cannot/will not rename. Hard errors may throw. */
    suspend fun rename(id: String, newName: String): String?
    suspend fun delete(id: String): Boolean
    /** Whether the provider advertises rename support for this document. */
    suspend fun canRename(id: String): Boolean
}

class NewDocument(val id: String, val output: OutputStream)

const val NO_SAFE_REPLACE =
    "This location cannot replace an existing file safely (the storage provider does not support renaming). " +
        "Nothing was changed. Choose “Keep both” or skip the file."

/**
 * Three-step replacement for providers without an atomic replace. It is NOT atomic:
 * a crash between steps leaves the original under a backup name, never lost.
 *
 *  1. rename existing -> backup        (failure: nothing changed)
 *  2. rename temp     -> final name    (failure: rename backup -> final; original restored)
 *  3. delete backup                    (best effort)
 *
 * The existing file is never deleted before the new data is in place under the final name.
 */
object SafeReplace {
    suspend fun replace(p: DocumentProvider, existingId: String, tempId: String, finalName: String, tempName: String, backupName: String): String {
        val backupId = try { p.rename(existingId, backupName) }
        catch (e: CancellationException) { throw e }
        catch (e: FsException) { throw FsException.Unsupported("$NO_SAFE_REPLACE (${e.message})") }
        catch (e: Exception) { throw FsException.Unsupported(NO_SAFE_REPLACE) }
            ?: throw FsException.Unsupported(NO_SAFE_REPLACE)

        val newId: String? = try { p.rename(tempId, finalName) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        if (newId == null) {
            val restored = try { p.rename(backupId, finalName) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (restored != null) throw FsException.Unsupported("Could not move the new file into place; the original file was restored unchanged.")
            throw FsException.ReplaceIncomplete(backupName, tempName)
        }
        try { p.delete(backupId) } catch (e: CancellationException) { throw e } catch (_: Exception) { /* leftover backup is harmless */ }
        return newId
    }
}

/** Opens write sessions for [DocumentProvider]s; see [SafeReplace] for the guarantees (and their limits). */
object StagedWrite {
    suspend fun begin(p: DocumentProvider, dirId: String, name: String, overwrite: Boolean): WriteSession {
        if (!PathSafety.isSafeName(name)) throw FsException.InvalidName(name)
        val existing = p.find(dirId, name)
        if (existing != null && (!overwrite || existing.isDirectory)) throw FsException.AlreadyExists(name)

        if (existing == null) return DirectSession(p, p.create(dirId, name))

        // Overwrite: fail fast, before any bytes are transferred, if the provider cannot do it safely.
        if (!p.canRename(existing.id)) throw FsException.Unsupported(NO_SAFE_REPLACE)
        val tempName = PartFiles.uniqueTempName(name)
        val doc = p.create(dirId, tempName)
        if (!p.canRename(doc.id)) {
            closeQuietly(doc.output); runCatching { p.delete(doc.id) }
            throw FsException.Unsupported(NO_SAFE_REPLACE)
        }
        return StagedSession(p, name, tempName, existing.id, doc)
    }

    private fun closeQuietly(o: OutputStream) { try { o.close() } catch (_: IOException) {} }

    private class Counting(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
        override fun close() { out.close() }
    }

    private class DirectSession(private val p: DocumentProvider, private val doc: NewDocument) : WriteSession {
        private val counting = Counting(doc.output)
        override val output: OutputStream get() = counting
        override val startOffset = 0L
        override suspend fun commit(): FsEntry = withContext(NonCancellable) {
            try { counting.close() } catch (e: IOException) { throw e.toFsException() }
            val st = p.stat(doc.id) ?: throw FsException.Io("destination missing after write")
            if (st.size >= 0 && st.size != counting.count) throw FsException.Verification("wrote ${counting.count} bytes but destination has ${st.size}")
            st
        }
        override suspend fun abort(keepPartial: Boolean) = withContext(NonCancellable) {
            closeQuietly(counting); runCatching { p.delete(doc.id) }; Unit
        }
    }

    private class StagedSession(
        private val p: DocumentProvider, private val name: String, private val tempName: String,
        private val existingId: String, private val doc: NewDocument,
    ) : WriteSession {
        private val counting = Counting(doc.output)
        private var preserve = false
        private var finished = false
        override val output: OutputStream get() = counting
        override val startOffset = 0L

        /** The swap runs to completion even if the caller is cancelled, so no half-replaced state is left behind. */
        override suspend fun commit(): FsEntry = withContext(NonCancellable) {
            try { counting.close() } catch (e: IOException) { throw e.toFsException() }
            val st = p.stat(doc.id) ?: throw FsException.Io("temporary file vanished")
            if (st.size >= 0 && st.size != counting.count) throw FsException.Verification("temporary file has ${st.size} bytes, expected ${counting.count}")
            try {
                val id = SafeReplace.replace(p, existingId, doc.id, name, tempName, PartFiles.backupName(name))
                finished = true
                p.stat(id) ?: throw FsException.Io("destination missing after replace")
            } catch (e: FsException.ReplaceIncomplete) { preserve = true; throw e }
        }

        override suspend fun abort(keepPartial: Boolean) = withContext(NonCancellable) {
            if (!preserve && !finished) { closeQuietly(counting); runCatching { p.delete(doc.id) } }
            Unit
        }
    }
}
