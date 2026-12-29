package com.qbiexyz.mypocketfinance.backup

import java.time.LocalDate
import kotlin.test.*

class CloudArchiveStoreTest {
    private val drive = FakeDrive()
    private val journal = object : ReceiptStore {
        val records = mutableMapOf<String, String>()
        override fun get(key: String) = records[key]
        override fun put(key: String, value: String?) {
            if (value == null) records.remove(key) else records[key] = value
        }
    }
    private val store get() = CloudArchiveStore(drive, journal)
    private fun day(day: Int) = CloudArchiveStore.name(LocalDate.of(2026, 12, day))
    private fun publish(name: String, value: String = name) {
        store.publish(name, value) { value.toByteArray() }
    }

    @Test fun restoreChecksTheSelectedRevisionEvenWhenNameAndSizeAreUnchanged() {
        val name = day(19)
        publish(name, "first")
        val previous = store.versions().single()
        publish(name, "later")
        val reads = drive.downloads
        assertFailsWith<CloudException> { store.restore(name, previous) }
        assertEquals(reads, drive.downloads)
        val fresh = store.versions().single()
        assertEquals("later", store.restore(name, fresh).decodeToString())
        drive.afterRead = { drive.seed(name, "again") }
        assertFailsWith<CloudException> { store.restore(name, fresh) }
    }

    @Test fun workbookCheckSharesOneListingAndNeverInvalidatesTheArchive() {
        publish(day(19))
        val lists = drive.listings
        val missing = store.inventory(day(19))
        assertEquals(lists + 1, drive.listings)
        assertTrue(missing.archiveIntact)
        assertEquals(CloudArchiveStore.WorkbookState.MISSING, missing.workbook)
        publish(CloudArchiveStore.WORKBOOK)
        assertEquals(CloudArchiveStore.WorkbookState.VERIFIED, store.inventory(day(19)).workbook)
        drive.seed(CloudArchiveStore.WORKBOOK)
        val changed = store.inventory(day(19))
        assertTrue(changed.archiveIntact)
        assertEquals(CloudArchiveStore.WorkbookState.CHANGED, changed.workbook)
    }

    @Test fun sameDayReplacementAndGapKeepMostRecentEarlierVerifiedDay() {
        val foreign = listOf(day(22), "MyPocketFinance-2026-02-30.zip", "memo.zip", "mpf-upload-not-ours.tmp")
        foreign.forEach { drive.seed(it) }
        publish(CloudArchiveStore.WORKBOOK)
        publish(day(19))
        publish(day(21))
        publish(day(23), "morning")
        store.prune(day(23))
        publish(day(23), "evening")
        store.prune(day(23))

        assertEquals(foreign.toSet() + setOf(day(21), day(23), CloudArchiveStore.WORKBOOK), drive.names)
        assertEquals(listOf(day(23), day(22), day(21)), store.versions().map { it.name })
        assertEquals("evening", store.restore(day(23)).decodeToString())
        assertEquals(listOf(day(19)), drive.deletions)
        assertNull(journal.get("file:" + day(19)))
        assertFalse(store.intact(day(22)))
        assertTrue(store.intact(day(21)))
    }

    @Test fun reinstallCanReadButCannotReplaceOrPruneUnprovenFiles() {
        publish(day(19))
        publish(day(21))
        publish(day(23))
        publish(CloudArchiveStore.WORKBOOK)
        journal.records.clear()
        assertEquals(day(23), store.restore(day(23)).decodeToString())
        assertFailsWith<IllegalArgumentException> { store.restore(CloudArchiveStore.WORKBOOK) }
        for (name in listOf(day(23), CloudArchiveStore.WORKBOOK)) {
            val error = assertFailsWith<CloudException> { store.publish(name, "replacement") { fail("No payload needed") } }
            assertTrue(error.message.orEmpty().contains(name))
            assertTrue(error.message.orEmpty().contains("已保留原檔"))
        }
        assertFailsWith<IllegalStateException> { store.prune(day(23)) }
        publish(day(24))
        store.prune(day(24))
        assertTrue(drive.deletions.isEmpty())
        assertEquals(5, drive.names.size)
    }

    @Test fun externallyChangedMetadataAndCaseCollisionsStopPublication() {
        publish(day(21))
        drive.seed(day(21), "new contents")
        assertFalse(store.intact(day(21)))
        assertFailsWith<CloudException> { publish(day(21), "overwrite") }
        drive.seed(day(22).lowercase())
        assertFailsWith<CloudException> { publish(day(22)) }
        assertEquals("new contents", store.restore(day(21)).decodeToString())
        assertEquals(1, drive.uploads)
    }

    @Test fun lostUploadOrRenameReplyRecoversAcrossRestartWithoutRegeneratingPayload() {
        for (number in 20..21) {
            drive.loseUpload = number == 20
            drive.loseRename = number == 21
            val name = day(number)
            assertTrue(assertFailsWith<CloudException> { publish(name) }.retryable)
            assertNotNull(journal.get("pending:zip"))
            assertFalse(store.intact(name))
            store.publish(name, name) { fail("Lost reply should be reconciled before generating a new file") }
            assertTrue(store.intact(name))
            assertEquals(name, store.restore(name).decodeToString())
            assertNull(journal.get("pending:zip"))
        }
        assertEquals(2, drive.uploads)
        assertEquals(2, drive.moves)
    }

    @Test fun unacknowledgedOldStageIsOnlyDiscardedWhenItsBytesMatch() {
        drive.loseUpload = true
        assertFailsWith<CloudException> { publish(day(20)) }
        val old = drive.names.single()
        publish(day(21))
        assertEquals(listOf(old), drive.deletions)

        drive.loseUpload = true
        assertFailsWith<CloudException> { publish(day(22)) }
        val changed = drive.names.single { it.endsWith(".tmp") }
        drive.seed(changed, "foreign data")
        assertFailsWith<CloudException> { publish(day(23)) }
        publish(day(23))
        assertTrue(changed in drive.names)
        assertTrue(store.intact(day(23)))
        assertEquals(listOf(old), drive.deletions)
    }

    @Test fun corruptedStageReadbackPreventsMoveAndCanBeRetried() {
        publish(day(21), "original")
        drive.corruptRead = true
        assertFailsWith<CloudException> { publish(day(21), "replacement") }
        assertEquals("original", store.restore(day(21)).decodeToString())
        assertEquals(1, drive.moves)
        store.publish(day(21), "replacement") { fail("Should verify the existing stage again") }
        assertEquals("replacement", store.restore(day(21)).decodeToString())
        assertEquals(2, drive.uploads)
    }

    @Test fun lostRenameAndUnexpectedDestinationAreNeverClaimed() {
        drive.loseRename = true
        assertFailsWith<CloudException> { publish(day(20)) }
        drive.seed(day(20), "somebody else")
        assertFailsWith<CloudException> { publish(day(20)) }
        assertFalse(store.intact(day(20)))
        assertFailsWith<CloudException> { publish(day(20)) }
        publish(day(21))
        assertEquals("somebody else", store.restore(day(20)).decodeToString())
        assertTrue(drive.deletions.isEmpty())
    }

    @Test fun probeReadsBothNamesAndRemovesOnlyItsOwnFile() {
        drive.seed("mpf-probe-not-ours")
        store.probe()
        assertEquals(2, drive.downloads)
        assertEquals(1, drive.moves)
        assertTrue(drive.deletions.single().endsWith(".bin"))
        drive.corruptRead = true
        assertFailsWith<CloudException> { store.probe() }
        drive.loseUpload = true
        assertFailsWith<CloudException> { store.probe() }
        drive.loseRename = true
        assertFailsWith<CloudException> { store.probe() }
        assertEquals(setOf("mpf-probe-not-ours"), drive.names)
        assertTrue(journal.records.isEmpty())
    }

    @Test fun malformedIntentCannotDirectCleanupToUnrelatedData() {
        val foreign = "memo.zip"
        drive.seed(foreign)
        val hash = CloudArchiveStore.digest(foreign.toByteArray())
        val forged = """{"stage":"$foreign","destination":"${day(19)}","sha":"$hash","identity":"old"}"""
        for (invalid in listOf(forged, "{incomplete")) {
            journal.put("pending:zip", invalid)
            assertFailsWith<CloudException> { publish(day(21)) }
            assertNull(journal.get("pending:zip"))
        }
        publish(day(21))
        assertTrue(foreign in drive.names)
        assertTrue(drive.deletions.isEmpty())
    }

    private class FakeDrive : CloudDrive {
        private var serial = 0L
        private val files = mutableMapOf<String, Pair<CloudFile, ByteArray>>()
        val names get() = files.keys.toSet()
        val deletions = mutableListOf<String>()
        var uploads = 0
        var moves = 0
        var downloads = 0
        var loseUpload = false
        var loseRename = false
        var corruptRead = false

        override fun validate() = Unit
        var listings = 0
        var afterRead: (() -> Unit)? = null
        override fun list() = files.values.map { it.first }.also { listings++ }
        fun seed(name: String, data: String = name) = save(name, data.toByteArray())
        private fun save(name: String, bytes: ByteArray): CloudFile {
            ++serial
            val file = CloudFile(serial, name, bytes.size.toLong(), serial.toString(), serial)
            files[name] = file to bytes.copyOf()
            return file
        }

        override fun upload(name: String, bytes: ByteArray): CloudFile {
            assertFalse(name in files)
            uploads++
            val result = save(name, bytes)
            if (loseUpload) {
                loseUpload = false
                throw CloudException("Lost upload reply", retryable = true)
            }
            return result
        }

        override fun rename(file: CloudFile, name: String, replace: CloudFile?): CloudFile {
            assertEquals(replace, files[name]?.first)
            assertEquals(file, files[file.name]?.first)
            moves++
            val result = file.copy(name = name)
            files[name] = result to files.remove(file.name)!!.second
            if (loseRename) {
                loseRename = false
                throw CloudException("Lost rename reply", retryable = true)
            }
            return result
        }

        override fun download(file: CloudFile, maxBytes: Int): ByteArray {
            assertEquals(file, files[file.name]?.first)
            assertTrue(file.size <= maxBytes)
            downloads++
            val result = files.getValue(file.name).second.copyOf()
            afterRead?.invoke()
            if (corruptRead) {
                corruptRead = false
                result[0] = result[0].inc()
            }
            return result
        }

        override fun delete(file: CloudFile) {
            assertEquals(file, files[file.name]?.first)
            files.remove(file.name)
            deletions.add(file.name)
        }
    }
}
