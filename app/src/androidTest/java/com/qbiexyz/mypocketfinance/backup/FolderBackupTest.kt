package com.qbiexyz.mypocketfinance.backup

import android.content.Context
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.core.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.UUID

/** Only a synthetic in-memory provider and a unique preference file. No real storage grants. */
@RunWith(AndroidJUnit4::class)
class FolderBackupTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferenceName = "zip-test-${UUID.randomUUID()}"
    private val prefs = context.getSharedPreferences(preferenceName, Context.MODE_PRIVATE)
    private val docs = MemoryFolder()
    private val folder = FolderBackup(prefs, docs)
    private val tree = Uri.parse("content://test/tree/demo")
    private val latest = Uri.withAppendedPath(tree, LedgerZip.FILE_NAME)
    private val original = LedgerSnapshot(accounts = listOf(Account("cash", "測試", AccountKind.CASH, 10000)))
    private val changed = original.copy(quickNames = listOf("便當🍱"))

    @After fun clean() {
        context.deleteSharedPreferences(preferenceName)
    }

    @Test fun regrantAndRestartKeepTheLatestFileAndForgetOnlyReleasesAccess() = runBlocking {
        folder.select(tree)
        folder.save(original)
        val again = FolderBackup(prefs, docs)
        assertNotNull(again.status().savedAt)
        assertEquals(original, again.readLatest())
        again.select(tree)
        again.save(changed)
        assertEquals(setOf(latest), docs.files.keys)
        assertEquals(changed, again.read(latest))
        assertEquals(changed, again.readLatest())
        assertNull(again.status().warning)
        again.forget()
        assertFalse(docs.granted)
        assertEquals(FolderStatus(), again.status())
        assertEquals(changed, LedgerZip.decode(docs.files.getValue(latest)))
    }

    @Test fun foreignOrExternallyChangedArchiveCanBePreviewedButNeverOverwritten() = runBlocking {
        folder.select(tree)
        docs.files[latest] = LedgerZip.encode(original)
        assertEquals(original, folder.readLatest())
        rejects { folder.save(changed) }
        assertEquals(original, folder.readLatest())
        assertNull(folder.status().savedAt)
        docs.files.clear()
        folder.save(original)
        docs.files[latest] = LedgerZip.encode(changed)
        rejects { folder.save(original) }
        assertEquals(setOf(latest), docs.files.keys)
        assertEquals(changed, folder.readLatest())
    }

    @Test fun emptyOrCorruptWriteAndLostPermissionPreserveTheGoodVersion() = runBlocking {
        folder.select(tree)
        folder.save(original)
        val before = folder.status()
        rejects { folder.save(LedgerSnapshot()) }
        docs.truncate = true
        rejects { folder.save(changed) }
        docs.truncate = false
        docs.granted = false
        rejects { folder.save(changed) }
        folder.select(tree)
        assertEquals(before.savedAt, folder.status().savedAt)
        // Truncation and a different document with the same URI are indistinguishable.
        assertTrue(folder.status().warning.orEmpty().contains("手動清除"))
        val partial = docs.files.keys.single { it != latest }
        assertEquals(original, folder.readLatest())
        folder.save(changed)
        assertEquals(changed, folder.readLatest())
        assertEquals(17, docs.files.getValue(partial).size)
        docs.files.remove(partial)
        folder.save(changed)
        assertNull(folder.status().warning)
    }

    @Test fun unsupportedOrFailedRenameRestoresOldVersionAndLostReplyReadsBackSuccess() = runBlocking {
        folder.select(tree)
        folder.save(original)
        docs.failBefore = 1
        rejects { folder.save(changed) }
        assertEquals(original, folder.readLatest())
        docs.failBefore = 2
        rejects { folder.save(changed) }
        assertEquals(setOf(latest), docs.files.keys)
        assertEquals(original, folder.readLatest())
        docs.lostReply = true
        folder.save(changed)
        assertEquals(setOf(latest), docs.files.keys)
        assertEquals(changed, folder.readLatest())
    }

    @Test fun processStoppedBetweenRenamesCanStillPreviewAndRetry() = runBlocking {
        folder.select(tree)
        folder.save(original)
        docs.crashBeforePublish = true
        try { folder.save(changed); fail("Expected interruption") } catch (_: Interruption) {}
        val reopened = FolderBackup(prefs, docs)
        assertNotNull(reopened.status().warning)
        assertEquals(original, reopened.readLatest())
        reopened.save(changed)
        assertEquals(changed, reopened.readLatest())
        assertNull(reopened.status().warning)
        assertEquals(setOf(latest), docs.files.keys)
    }

    @Test fun interruptedFirstExportRemainsReadableAndIsNotLostOnRetry() = runBlocking {
        folder.select(tree)
        docs.crashBeforePublish = true
        try { folder.save(original); fail("Expected interruption") } catch (_: Interruption) {}
        val reopened = FolderBackup(prefs, docs)
        assertEquals(original, reopened.readLatest())
        docs.truncate = true
        rejects { reopened.save(changed) }
        assertEquals(original, reopened.readLatest())
        assertTrue(docs.files.containsKey(latest))
        assertNotNull(reopened.status().warning)
    }

    @Test fun cleanupFailureIsSeparateAndChangedPriorFileCannotBePruned() = runBlocking {
        folder.select(tree)
        folder.save(original)
        docs.rejectCleanup = true
        folder.save(changed)
        assertNotNull(folder.status().warning)
        assertEquals(changed, folder.readLatest())
        val old = docs.files.keys.single { it != latest }
        val unrelated = "Do not erase".toByteArray()
        docs.files[old] = unrelated
        docs.rejectCleanup = false
        folder.save(original)
        assertArrayEquals(unrelated, docs.files.getValue(old))
        assertEquals(original, folder.readLatest())
        assertTrue(folder.status().warning.orEmpty().contains("手動清除"))
    }

    @Test fun terminationAfterWriteKeepsTheReceiptAndRetryCleansOnlyTheExpectedFile() = runBlocking {
        folder.select(tree)
        folder.save(original)
        docs.crashAfterWrite = true
        try { folder.save(changed); fail("Expected interruption") } catch (_: Interruption) {}
        val staged = docs.files.keys.single { it != latest }
        assertEquals(staged.toString(), prefs.getString("new_uri", null))
        assertFalse(prefs.getBoolean("verified", true))
        val reopened = FolderBackup(prefs, docs)
        assertNotNull(reopened.status().warning)
        assertEquals(original, reopened.readLatest())
        reopened.save(changed)
        assertEquals(changed, reopened.readLatest())
        assertNull(reopened.status().warning)
        assertEquals(setOf(latest), docs.files.keys)
    }

    @Test fun failedWriteOrReadbackAndFailedCleanupRemainVisibleAndRecoverOnNextSave() = runBlocking {
        folder.select(tree)
        folder.save(original)
        for (writeFailed in listOf(true, false)) {
            docs.rejectCleanup = true
            docs.failAfterWrite = writeFailed
            docs.failReadback = !writeFailed
            rejects { folder.save(changed) }
            val reopened = FolderBackup(prefs, docs)
            val pending = docs.files.keys.single { it != latest }
            assertTrue(reopened.status().warning.orEmpty().contains(pending.lastPathSegment!!))
            assertEquals(original, reopened.readLatest())
            docs.rejectCleanup = false
            reopened.save(original)
            assertNull(reopened.status().warning)
            assertEquals(setOf(latest), docs.files.keys)
        }
    }

    @Test fun pathReusedDuringFailedWriteCannotGrantPermissionToDelete() = runBlocking {
        folder.select(tree)
        folder.save(original)
        docs.replaceDuringWrite = true
        rejects { folder.save(changed) }
        val stale = docs.files.keys.single { it != latest }
        val reopened = FolderBackup(prefs, docs)
        assertTrue(reopened.status().warning.orEmpty().contains("手動清除"))
        reopened.save(changed)
        assertEquals(changed, reopened.readLatest())
        assertArrayEquals("foreign".toByteArray(), docs.files.getValue(stale))
        assertNotNull(reopened.status().warning)
    }

    @Test fun changingOrForgettingTheFolderWarnsAndNeverDeletesAnInterruptedCopy() = runBlocking {
        folder.select(tree)
        for (forget in listOf(false, true)) {
            docs.crashAfterWrite = true
            try { folder.save(changed); fail("Expected interruption") } catch (_: Interruption) {}
            val before = docs.files.keys.toSet()
            if (forget) folder.forget() else folder.select(Uri.parse("content://test/tree/other"))
            assertTrue(folder.status().warning.orEmpty().contains("原資料夾"))
            assertEquals(before, docs.files.keys)
        }
    }

    private suspend fun rejects(block: suspend () -> Unit) {
        try {
            block()
            fail("Unexpected replacement")
        } catch (e: FolderBackupException) {
            assertFalse(e.message.orEmpty().contains("private"))
        }
    }

    private class Interruption : Error()

    private class MemoryFolder : FolderDocuments {
        val files = mutableMapOf<Uri, ByteArray>()
        var granted = false
        private var selected: Uri? = null
        var failBefore = 0
        var crashBeforePublish = false
        var crashAfterWrite = false
        var failAfterWrite = false
        var failReadback = false
        var replaceDuringWrite = false
        private var failedRead: Uri? = null
        var lostReply = false
        var truncate = false
        var rejectCleanup = false

        override fun select(tree: Uri): String {
            selected = tree
            granted = true
            return "測試資料夾"
        }

        override fun release(tree: Uri) { if (selected == tree) granted = false }

        override fun find(tree: Uri, name: String): Uri? {
            if (!granted) throw SecurityException("private")
            return Uri.withAppendedPath(tree, name).takeIf(files::containsKey)
        }

        override fun create(tree: Uri, name: String): Uri =
            Uri.withAppendedPath(tree, name).also { files[it] = byteArrayOf() }

        override fun rename(file: Uri, name: String): Uri {
            if (failBefore > 0 && --failBefore == 0) throw IOException("private")
            if (crashBeforePublish && name == LedgerZip.FILE_NAME) {
                crashBeforePublish = false
                throw Interruption()
            }
            val dest = Uri.parse(file.toString().substringBeforeLast('/') + "/" + name)
            check(dest !in files)
            files[dest] = checkNotNull(files.remove(file))
            if (lostReply && name == LedgerZip.FILE_NAME) throw IOException("private")
            return dest
        }

        override fun delete(file: Uri) {
            if (rejectCleanup) throw IOException("private")
            files.remove(file)
        }

        override fun write(file: Uri, data: ByteArray) {
            files[file] = if (truncate) data.copyOf(17) else data.copyOf()
            if (crashAfterWrite) {
                crashAfterWrite = false
                throw Interruption()
            }
            if (replaceDuringWrite) {
                replaceDuringWrite = false
                files[file] = "foreign".toByteArray()
                throw IOException("private")
            }
            if (failAfterWrite) {
                failAfterWrite = false
                throw IOException("private")
            }
            if (failReadback) {
                failReadback = false
                failedRead = file
            }
        }

        override fun read(file: Uri): ByteArray {
            if (failedRead == file) {
                failedRead = null
                throw IOException("private")
            }
            return files.getValue(file).copyOf()
        }
    }
}
