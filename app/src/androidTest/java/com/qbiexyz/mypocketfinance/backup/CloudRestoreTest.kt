package com.qbiexyz.mypocketfinance.backup

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.data.LedgerRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Room, Keystore and the real scheduler, with isolated preferences and a synthetic cloud. */
@RunWith(AndroidJUnit4::class)
class CloudRestoreTest {
    private class ClockFixture(var now: Instant) : Clock() {
        override fun getZone() = CloudArchiveStore.zone
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = now
    }

    private class TestContext(base: Context) : ContextWrapper(base) {
        private val prefix = "test-${UUID.randomUUID()}-"
        private val names = mutableSetOf<String>()
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            names.add(prefix + name)
            return baseContext.getSharedPreferences(prefix + name, mode)
        }
        fun clear() { names.forEach { baseContext.deleteSharedPreferences(it) } }
    }

    private class Drive : CloudDrive {
        private var serial = 0L
        var failExcel = false
        var interruptExcel = false
        var expired = false
        val written = mutableListOf<String>()
        val stepsOnRename = mutableListOf<BackupStep?>()
        val files = mutableMapOf<CloudFile, ByteArray>()
        override fun validate() = Unit
        override fun list(): List<CloudFile> {
            if (expired) throw CloudException("需要授權", reconnect = true)
            return files.keys.toList()
        }
        override fun upload(name: String, bytes: ByteArray): CloudFile {
            val file = CloudFile(++serial, name, bytes.size.toLong(), serial.toString(), serial)
            files[file] = bytes.copyOf()
            return file
        }
        override fun rename(file: CloudFile, name: String, replace: CloudFile?): CloudFile {
            stepsOnRename += BackupDiagnostics.progress.value?.step
            if (name == CloudArchiveStore.WORKBOOK && interruptExcel) throw kotlinx.coroutines.CancellationException("測試中斷")
            if (name == CloudArchiveStore.WORKBOOK && failExcel) throw CloudException("測試失敗", retryable = true)
            if (replace != null) check(files.remove(replace) != null)
            written += name
            return file.copy(name = name).also { files[it] = files.remove(file)!! }
        }
        override fun download(file: CloudFile, maxBytes: Int) = files.getValue(file).copyOf()
        override fun delete(file: CloudFile) { check(files.remove(file) != null) }
    }

    private val clock = ClockFixture(Instant.parse("2026-12-21T02:00:00Z"))
    private val drive = Drive()
    private lateinit var context: TestContext
    private lateinit var manager: BackupManager
    private lateinit var repository: LedgerRepository
    private val folder = "example folder"
    private var isolated = false
    private val fixture = LedgerSnapshot(
            accounts = listOf(Account("cash", "測試現金", AccountKind.CASH, openingMinor = 100_000)),
            categories = listOf(Category("food", "生活", "餐飲")),
            transactions = listOf(Transaction("lunch", "2026-10-14", TransactionType.EXPENSE,
                "測試午餐", 12_500, fromAccountId = "cash", categoryId = "food"))
        )

    private suspend fun challenge(): String {
        val state = Uri.parse(manager.startLogin("client-id", folder)).getQueryParameter("state")
        return "pcloud-oauth://${context.packageName}#access_token=fixture-only&hostname=api.pcloud.com&locationid=1&uid=12345&state=$state"
    }

    @Before fun prepare() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        check(app.packageName == "com.qbiexyz.mypocketfinance.debug" && !BackupManager(app).connected())
        context = TestContext(app)
        manager = BackupManager(context, clock, { clock.zone }) { _, name -> check(name == folder); drive }
        repository = LedgerRepository.get(app)
        check(!repository.snapshot().hasLedger())
        isolated = true
        repository.replace(fixture, requireEmpty = true)
        manager.finishLogin(challenge())
    }

    @After fun cleanup() = runBlocking {
        if (isolated) {
            manager.disconnect()
            repository.replace(LedgerSnapshot(), requireEmpty = false)
            context.clear()
        }
    }

    @Test fun manualWithoutSchedulePublishesBothAndRestoreDoesNotReplaceRoom() = runBlocking {
        assertFalse(manager.dailyEnabled())
        val path = manager.backupNow()
        assertEquals(listOf(path, CloudArchiveStore.WORKBOOK), drive.written)
        assertEquals(listOf(BackupStep.ZIP, BackupStep.WORKBOOK), drive.stepsOnRename)
        assertNull(BackupDiagnostics.progress.value)
        assertEquals("2026-12-21 10:00", manager.health().zipTime)
        assertEquals(manager.health().zipTime, manager.health().excelTime)
        assertFalse(manager.health().excelBehind)
        assertEquals(listOf(path), manager.listBackupDetails().map { it.name })
        repository.replace(LedgerSnapshot(), requireEmpty = false)
        assertEquals(fixture.transactions, manager.download(path).transactions)
        assertFalse(repository.snapshot().hasLedger())
        assertFalse(manager.health().details.contains("fixture-only"))
        assertEquals(folder, manager.health().directory)
    }

    @Test fun missingWorkbookDoesNotInvalidateZipOrTriggerRepeatedBackgroundUploads() = runBlocking {
        val path = manager.backupNow()
        val selected = manager.listBackupDetails().single()
        drive.delete(drive.files.keys.single { it.name == CloudArchiveStore.WORKBOOK })
        manager.enableDaily()
        repeat(2) {
            clock.now = clock.now.plus(1, ChronoUnit.DAYS)
            assertEquals(path, manager.backupIfDue())
            assertTrue(manager.health().excelError.orEmpty().contains("找不到"))
            assertEquals(2, drive.written.size)
        }
        assertEquals(fixture.transactions, manager.download(path, selected).transactions)
        manager.backupNow()
        assertNull(manager.health().excelError)
        assertEquals(4, drive.written.size)
    }

    @Test fun sameDayAndSkippedDayUseLatestTwoDistinctDaysAndOneReport() = runBlocking {
        val first = manager.backupNow()
        assertEquals(first, manager.backupNow())
        manager.enableDaily()
        clock.now = clock.now.plus(1, ChronoUnit.DAYS)
        assertEquals(first, manager.backupIfDue())
        assertNull(manager.backupIfDue())
        assertEquals(4, drive.written.size)
        clock.now = clock.now.plus(1, ChronoUnit.DAYS)
        repository.replace(fixture.copy(transactions = emptyList()), requireEmpty = false)
        assertNull(manager.backupIfDue("obsolete"))
        assertEquals("MyPocketFinance-2026-12-23.zip", manager.backupIfDue())
        assertEquals(6, drive.written.size)
        assertEquals(2, manager.listBackupDetails().size)
        clock.now = clock.now.plus(1, ChronoUnit.DAYS)
        manager.backupNow()
        assertFalse(manager.listBackupDetails().any { it.name == first })
        assertEquals(3, drive.files.size)
    }

    @Test fun quoteRolloverChecksForDeletedWorkbookDuringPruning() = runBlocking {
        val first = manager.backupNow()
        manager.enableDaily()
        drive.delete(drive.files.keys.single { it.name == CloudArchiveStore.WORKBOOK })
        val history = CloseHistory("2026-12-21",
            prices = listOf(OfficialClose("0050", "2026-12-21", 8200L, CloseMarket.TWSE)),
            coverage = listOf(CloseCoverage("0050", "2026-12-21", "2026-12-21")))
        repository.replace(repository.snapshot().copy(closeHistory = history), requireEmpty = false)
        clock.now = clock.now.plus(7, ChronoUnit.DAYS)
        val second = checkNotNull(manager.backupIfDue())
        assertNotEquals(first, second)
        assertTrue(manager.health().excelError.orEmpty().contains("找不到"))
        assertEquals(listOf(first, CloudArchiveStore.WORKBOOK, second), drive.written)
    }

    @Test fun quoteOnlyChangeDefersZipForOneWeekAndNeverRefreshesReport() = runBlocking {
        val first = manager.backupNow()
        manager.enableDaily()
        val quotes = CloseHistory("2026-12-21",
            prices = listOf(OfficialClose("0050", "2026-12-21", 8200L, CloseMarket.TWSE)),
            coverage = listOf(CloseCoverage("0050", "2026-12-21", "2026-12-21")))
        val snapshot = repository.snapshot()
        val updated = snapshot.copy(closeHistory = quotes)
        assertEquals(BackupContent.of(snapshot).ledger, BackupContent.of(updated).ledger)
        assertNotEquals(BackupContent.of(snapshot).quotes, BackupContent.of(updated).quotes)
        repository.replace(updated, requireEmpty = false)
        clock.now = clock.now.plus(6, ChronoUnit.DAYS)
        assertEquals(first, manager.backupIfDue())
        assertEquals(listOf(first, CloudArchiveStore.WORKBOOK), drive.written)
        clock.now = clock.now.plus(1, ChronoUnit.DAYS)
        val next = checkNotNull(manager.backupIfDue())
        assertNotEquals(first, next)
        assertEquals("2026-12-28 10:00", manager.health().zipTime)
        assertEquals("2026-12-21 10:00", manager.health().excelTime)
        assertFalse(manager.health().retryBackup)
        assertEquals(listOf(first, CloudArchiveStore.WORKBOOK, next), drive.written)
        assertEquals(quotes.prices, manager.download(next).closeHistory.prices)
        clock.now = clock.now.plus(7, ChronoUnit.DAYS)
        assertEquals(next, manager.backupIfDue())
        assertEquals(3, drive.written.size)
    }

    @Test fun sameAccountReauthorizationPreservesScheduleButOtherAccountStartsDisabled() = runBlocking {
        manager.enableDaily()
        manager.finishLogin(challenge())
        assertTrue(manager.dailyEnabled())
        manager.finishLogin(challenge().replace("uid=12345", "uid=56789"))
        assertTrue(manager.connected())
        assertFalse(manager.dailyEnabled())
        assertNull(manager.health().cloudLedger)
    }

    @Test fun retryOnlyUnfinishedReportAndClearAlert() = runBlocking {
        drive.failExcel = true
        assertTrue(runCatching { manager.backupNow() }.exceptionOrNull() is CloudException)
        assertTrue(manager.health().needsAttention)
        assertNotNull(manager.health().excelError)
        assertTrue(manager.health().retryBackup)
        assertTrue(manager.health().excelBehind)
        assertEquals("2026-12-21 10:00", manager.health().zipTime)
        assertNull(manager.health().excelTime)
        assertEquals(BackupIssue.EXCEL, manager.health().alerts.single().issue)
        assertNull(BackupDiagnostics.progress.value)
        assertEquals(1, manager.listBackupDetails().size)
        drive.failExcel = false
        val path = manager.backupNow()
        assertEquals(listOf(path, CloudArchiveStore.WORKBOOK), drive.written)
        assertNull(manager.health().excelError)
        assertFalse(manager.health().needsAttention)
        assertFalse(manager.health().retryBackup)
        assertFalse(manager.health().excelBehind)
        assertEquals(listOf(BackupStep.ZIP, BackupStep.WORKBOOK, BackupStep.WORKBOOK), drive.stepsOnRename)
    }

    @Test fun changeBetweenAttemptsNeedsNewArchiveBeforeRetryingReport() = runBlocking {
        drive.failExcel = true
        assertTrue(runCatching { manager.backupNow() }.exceptionOrNull() is CloudException)
        val changed = fixture.copy(transactions = emptyList())
        repository.replace(changed, requireEmpty = false)
        drive.failExcel = false
        val path = manager.backupNow()
        assertEquals(listOf(path, path, CloudArchiveStore.WORKBOOK), drive.written)
        assertEquals(changed.transactions, manager.download(path).transactions)
        assertFalse(manager.health().needsAttention)
    }

    @Test fun interruptionAfterArchiveCommitIsRecoverableWithoutUploadingTheSameZipAgain() = runBlocking {
        drive.interruptExcel = true
        assertTrue(runCatching { manager.backupNow() }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertNull(BackupDiagnostics.progress.value)
        assertNull(manager.health().excelError)
        assertTrue(manager.health().excelBehind)
        assertTrue(manager.health().retryBackup)
        drive.interruptExcel = false
        val path = manager.backupNow()
        assertEquals(listOf(path, CloudArchiveStore.WORKBOOK), drive.written)
        assertFalse(manager.health().excelBehind)
        assertFalse(manager.health().retryBackup)
    }

    @Test fun localDisconnectionDoesNotDeleteFilesOrAcceptStaleCallback() = runBlocking {
        manager.backupNow()
        manager.enableDaily()
        val pending = challenge()
        manager.disconnect()
        assertTrue(runCatching { manager.finishLogin(pending) }.isFailure)
        assertFalse(manager.connected())
        manager.finishLogin(challenge())
        assertFalse(manager.dailyEnabled())
        assertEquals(1, manager.listBackupDetails().size)
        manager.backupNow()
        assertEquals(2, drive.files.size)
    }

    @Test fun callbackRequiresFreshMatchAndCanBeConsumedOnlyOnce() = runBlocking {
        val url = challenge()
        assertTrue(runCatching { manager.finishLogin(url + "bad") }.isFailure)
        manager.finishLogin(url)
        assertTrue(runCatching { manager.finishLogin(url) }.isFailure)
        val next = challenge()
        clock.now = clock.now.plus(16, ChronoUnit.MINUTES)
        assertTrue(runCatching { manager.finishLogin(next) }.isFailure)
        assertTrue(runCatching { manager.startLogin("ok", "../other") }.isFailure)
        assertTrue(manager.connected())
    }

    @Test fun missingLedgerNeverOverwritesAndExpiredSessionRequestsReconnect() = runBlocking {
        manager.backupNow()
        repository.replace(LedgerSnapshot(), requireEmpty = false)
        assertTrue(runCatching { manager.backupNow() }.exceptionOrNull() is NoLedgerToBackupException)
        assertEquals(2, drive.written.size)
        drive.expired = true
        assertTrue(runCatching { manager.listBackupDetails() }.isFailure)
        assertTrue(manager.health().reconnect)
        drive.expired = false
        manager.finishLogin(challenge())
        assertFalse(manager.health().reconnect)
    }

    @Test fun backwardsClockAndDisabledScheduleDoNotRunFutureJobs() = runBlocking {
        manager.enableDaily()
        clock.now = clock.now.plus(2, ChronoUnit.DAYS)
        manager.backupIfDue()
        clock.now = clock.now.minus(2, ChronoUnit.DAYS)
        manager.rearmAfterSystemChange()
        assertFalse(manager.isDue())
        clock.now = clock.now.plus(1, ChronoUnit.DAYS)
        assertTrue(manager.isDue())
        manager.disableDaily()
        assertNull(manager.backupIfDue())
    }
}
