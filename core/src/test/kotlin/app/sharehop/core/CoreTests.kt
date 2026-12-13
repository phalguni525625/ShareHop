package app.sharehop.core

import app.sharehop.core.fs.JavaFileSystem
import app.sharehop.core.fs.Names
import app.sharehop.core.fs.PathSafety
import app.sharehop.core.fs.list
import app.sharehop.core.model.FsEntry
import app.sharehop.core.model.FsException
import app.sharehop.core.model.toFsException
import app.sharehop.core.util.EntrySorting
import app.sharehop.core.util.SortField
import app.sharehop.core.util.SortOptions
import app.sharehop.core.zip.ZipOps
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class PathSafetyTest {
    @Test fun rejectsTraversalAndSeparators() {
        assertFalse(PathSafety.isSafeName(".."))
        assertFalse(PathSafety.isSafeName("a/b"))
        assertFalse(PathSafety.isSafeName("a\\b"))
        assertFalse(PathSafety.isSafeName(""))
        assertTrue(PathSafety.isSafeName("résumé 日本語.txt"))
    }
    @Test fun zipSlipPathsAreRejected() {
        assertNull(PathSafety.safeRelativeSegments("../evil"))
        assertNull(PathSafety.safeRelativeSegments("/etc/passwd"))
        assertNull(PathSafety.safeRelativeSegments("C:\\x"))
        assertNull(PathSafety.safeRelativeSegments("a/../../b"))
        assertEquals(listOf("a", "b.txt"), PathSafety.safeRelativeSegments("a/b.txt"))
        assertEquals(listOf("a", "b.txt"), PathSafety.safeRelativeSegments("a\\b.txt"))
    }
    @Test fun sanitizeProducesSafeNames() {
        assertTrue(PathSafety.isSafeName(PathSafety.sanitizeName("a:b*c?.txt")))
        assertTrue(PathSafety.isSafeName(PathSafety.sanitizeName("..")))
        assertTrue(PathSafety.isSafeName(PathSafety.sanitizeName("")))
    }
}

class NamesTest {
    @Test fun split() {
        assertEquals("a.tar" to ".gz", Names.split("a.tar.gz"))
        assertEquals(".bashrc" to "", Names.split(".bashrc"))
        assertEquals("noext" to "", Names.split("noext"))
    }
    @Test fun uniqueNameSkipsTaken() = runBlocking {
        val taken = setOf("a.txt", "a (1).txt", "a (2).txt")
        assertEquals("a (3).txt", Names.uniqueName("a.txt") { it in taken })
        assertEquals("free.txt", Names.uniqueName("free.txt") { it in taken })
    }
}

class SortingTest {
    private fun f(n: String, size: Long = 1, m: Long = 0, dir: Boolean = false, hidden: Boolean = false) =
        FsEntry(n, n, dir, size, m, isHidden = hidden)

    @Test fun naturalOrderAndFoldersFirst() {
        val l = listOf(f("file10"), f("file2"), f("Zdir", dir = true), f("file1"))
        val r = EntrySorting.apply(l, SortOptions(), true, "").map { it.name }
        assertEquals(listOf("Zdir", "file1", "file2", "file10"), r)
    }
    @Test fun descendingBySize() {
        val l = listOf(f("a", 5), f("b", 50), f("c", 20))
        assertEquals(listOf("b", "c", "a"), EntrySorting.apply(l, SortOptions(SortField.SIZE, ascending = false), true, "").map { it.name })
    }
    @Test fun hiddenAndQueryFilter() {
        val l = listOf(f(".h", hidden = true), f("Report.pdf"), f("notes.txt"))
        assertEquals(2, EntrySorting.apply(l, SortOptions(), false, "").size)
        assertEquals(listOf("Report.pdf"), EntrySorting.apply(l, SortOptions(), true, "port").map { it.name })
    }
}

class ErrorMappingTest {
    @Test fun invalidPathMapsToInvalidName() {
        assertTrue(java.nio.file.InvalidPathException("a\u0000b", "bad").toFsException() is FsException.InvalidName)
    }
    @Test fun noSpaceIsDetected() {
        assertTrue(IOException("No space left on device").toFsException() is FsException.NoSpace)
        assertTrue(IOException("boom").toFsException().retryable)
        assertFalse(FsException.AccessDenied("x").retryable)
    }
}

class JavaFileSystemAndZipTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun writeCommitIsAtomicAndAbortCleansUp() = runBlocking {
        val fs = JavaFileSystem()
        val dir = tmp.newFolder().absolutePath
        val s = fs.beginWrite(dir, "a.bin", false, 3)
        s.output.write(byteArrayOf(1, 2, 3))
        assertNull(fs.findChild(dir, "a.bin"))            // not visible before commit
        s.commit()
        assertEquals(3L, fs.findChild(dir, "a.bin")!!.size)
        val s2 = fs.beginWrite(dir, "b.bin", false, 1)
        s2.output.write(9); s2.abort(false)
        assertEquals(listOf("a.bin"), fs.list(dir).map { it.name })
        try { fs.beginWrite(dir, "a.bin", false, 1); fail() } catch (_: FsException.AlreadyExists) {}
    }

    @Test fun resumeContinuesPartialFile() = runBlocking {
        val fs = JavaFileSystem()
        val dir = tmp.newFolder().absolutePath
        val s = fs.beginWrite(dir, "r.bin", false, 6)
        s.output.write(byteArrayOf(1, 2, 3)); s.abort(keepPartial = true)
        val s2 = fs.beginWrite(dir, "r.bin", false, 6, resumeFrom = 3)
        assertEquals(3L, s2.startOffset)
        s2.output.write(byteArrayOf(4, 5, 6)); s2.commit()
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), java.io.File(dir, "r.bin").readBytes())
    }

    @Test fun zipRoundTripPreservesTreeAndUnicode() = runBlocking {
        val fs = JavaFileSystem()
        val src = tmp.newFolder("src"); val out = tmp.newFolder("out")
        java.io.File(src, "dir/sub").mkdirs()
        java.io.File(src, "dir/ü ñ 日本.txt").writeText("héllo")
        java.io.File(src, "dir/sub/empty").mkdirs()
        val root = fs.stat(java.io.File(src, "dir").absolutePath)!!
        val zip = ZipOps.createZip(fs, listOf(root), fs, out.absolutePath, "dir.zip")
        val ex = tmp.newFolder("ex")
        val folder = ZipOps.extractZip(fs, zip, fs, ex.absolutePath)
        assertEquals("héllo", java.io.File(folder.id, "dir/ü ñ 日本.txt").readText())
        assertTrue(java.io.File(folder.id, "dir/sub/empty").isDirectory)
    }

    @Test fun zipSlipArchiveIsRejected() = runBlocking {
        val fs = JavaFileSystem()
        val dir = tmp.newFolder()
        val zipFile = java.io.File(dir, "evil.zip")
        java.util.zip.ZipOutputStream(zipFile.outputStream()).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("../escape.txt")); z.write(1); z.closeEntry()
        }
        val ex = tmp.newFolder()
        try { ZipOps.extractZip(fs, fs.stat(zipFile.absolutePath)!!, fs, ex.absolutePath); fail("expected rejection") }
        catch (_: FsException.InvalidName) {}
        assertFalse(java.io.File(ex.parentFile, "escape.txt").exists())
    }
}
