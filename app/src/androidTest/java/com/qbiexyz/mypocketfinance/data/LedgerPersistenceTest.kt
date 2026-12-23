package com.qbiexyz.mypocketfinance.data

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.core.Account
import com.qbiexyz.mypocketfinance.core.AccountKind
import com.qbiexyz.mypocketfinance.core.Category
import com.qbiexyz.mypocketfinance.core.Favorite
import com.qbiexyz.mypocketfinance.core.Ledger
import com.qbiexyz.mypocketfinance.core.LedgerJson
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import com.qbiexyz.mypocketfinance.core.SnapshotChecks
import com.qbiexyz.mypocketfinance.core.Transaction
import com.qbiexyz.mypocketfinance.core.TransactionType
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** These tests use isolated names; they never open or clear the user's finance.db. */
@RunWith(AndroidJUnit4::class)
class LedgerPersistenceTest {
    private lateinit var context: IsolatedContext
    private lateinit var repository: LedgerRepository
    private lateinit var database: FinanceDatabase
    private lateinit var safety: SafetyStore

    @Before fun setUp() {
        context = IsolatedContext(InstrumentationRegistry.getInstrumentation().targetContext)
        // The production singleton remains untouched. No test-only factory is needed in main code.
        repository = LedgerRepository::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(context)
        database = LedgerRepository::class.java.getDeclaredField("db")
            .apply { isAccessible = true }.get(repository) as FinanceDatabase
        safety = SafetyStore(context)
    }

    @After fun tearDown() {
        if (::database.isInitialized) database.close()
        if (::context.isInitialized) {
            context.deleteDatabase("finance.db")
            context.noBackupFilesDir.deleteRecursively()
        }
    }

    @Test fun editingOneOfThousandTransactionsOnlyRewritesThatRow() = runBlocking {
        val bank = Account("test-bank", "測試帳戶", AccountKind.BANK)
        val book = LedgerSnapshot(accounts = listOf(bank), transactions = (1..1000).map {
            Transaction("income-$it", "2025-01-01", TransactionType.INCOME, "收入$it", 100L, toAccountId = bank.id)
        })
        repository.replace(book, requireEmpty = true)
        val db = database.openHelper.writableDatabase
        db.execSQL("CREATE TABLE audit_entries (kind TEXT)")
        for (table in listOf("transactions", "accounts")) for (verb in listOf("INSERT", "DELETE", "UPDATE")) {
            db.execSQL("CREATE TRIGGER audit_${table}_$verb AFTER $verb ON $table BEGIN INSERT INTO audit_entries VALUES ('$table'); END")
        }
        repository.mutate { source ->
            source.copy(transactions = source.transactions.map { if (it.id == "income-500") it.copy(title = "修訂名稱") else it })
        }
        db.query("SELECT COUNT(*), COUNT(DISTINCT kind), MIN(kind) FROM audit_entries").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertTrue(cursor.getInt(0) in 1..2)
            assertEquals(1, cursor.getInt(1))
            assertEquals("transactions", cursor.getString(2))
        }
        val after = repository.snapshot()
        assertEquals("修訂名稱", after.transactions.single { it.id == "income-500" }.title)
        assertEquals(1000, after.transactions.size)
        assertEquals(Ledger.balances(book), Ledger.balances(after))
    }

    @Test fun replaceReadsBackAllFieldsAndSavesPreviousLedger() = runBlocking {
        val previous = fixture("before")
        val imported = fixture("imported")
        repository.replace(previous, requireEmpty = true)
        val previewCurrent = repository.snapshot()

        repository.replace(imported, requireEmpty = false, expectedCurrent = previewCurrent, beforeReplace = safety::save)

        assertEquals(emptyList<String>(), SnapshotChecks.compare(imported, repository.snapshot()))
        assertTrue(safety.exists())
        assertEquals(emptyList<String>(), SnapshotChecks.compare(previous, safety.read()))
    }

    @Test fun versionOneDatabaseMigrationPreservesEveryFinancialPayloadAndProvidesQuickNames() = runBlocking {
        val original = fixture("v1").copy(schemaVersion = 1)
        // Build the released v1 table shape directly; the repository has not opened its lazy Room database yet.
        context.openOrCreateDatabase("finance.db", Context.MODE_PRIVATE, null).use { legacy ->
            legacy.execSQL("CREATE TABLE accounts (id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE TABLE categories (id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE TABLE transactions (id TEXT NOT NULL, date TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE INDEX index_transactions_date ON transactions (date)")
            legacy.execSQL("CREATE TABLE favorites (id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE TABLE ledger_version (id INTEGER NOT NULL, value INTEGER NOT NULL, PRIMARY KEY(id))")
            original.accounts.forEach { legacy.execSQL("INSERT INTO accounts VALUES (?, ?)", arrayOf(it.id, LedgerJson.format.encodeToString(it))) }
            original.categories.forEach { legacy.execSQL("INSERT INTO categories VALUES (?, ?)", arrayOf(it.id, LedgerJson.format.encodeToString(it))) }
            original.transactions.forEach { legacy.execSQL("INSERT INTO transactions VALUES (?, ?, ?)", arrayOf(it.id, it.date, LedgerJson.format.encodeToString(it))) }
            original.favorites.forEach { legacy.execSQL("INSERT INTO favorites VALUES (?, ?)", arrayOf(it.id, LedgerJson.format.encodeToString(it))) }
            legacy.execSQL("INSERT INTO ledger_version VALUES (1, 1)")
            legacy.version = 1
        }

        val migrated = repository.snapshot()

        assertEquals(10, migrated.schemaVersion)
        assertEquals(listOf("吃", "飲料"), migrated.quickNames)
        assertEquals(emptyList<String>(), SnapshotChecks.compare(original, migrated))
        assertEquals(original.accounts, migrated.accounts)
        assertEquals(original.transactions, migrated.transactions)
        assertEquals(7, database.openHelper.readableDatabase.version)
        database.openHelper.readableDatabase.query("SELECT payload FROM transactions WHERE id = 'v1-expense'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(LedgerJson.format.encodeToString(original.transactions.single()), cursor.getString(0))
        }
    }

    @Test fun quickNameChangesPersistAndOldBackupRestoreNormalizesFormat() = runBlocking {
        val previous = fixture("previous").copy(quickNames = listOf("飲料", "吃", "交通"))
        repository.replace(previous, requireEmpty = true)
        assertEquals(previous.quickNames, repository.snapshot().quickNames)
        repository.mutate { it.copy(quickNames = listOf("交通", "吃")) }
        assertEquals(listOf("交通", "吃"), repository.snapshot().quickNames)
        assertEquals(previous.transactions, repository.snapshot().transactions)

        val oldBackup = fixture("old").copy(schemaVersion = 1)
        repository.replace(oldBackup, requireEmpty = false)
        assertEquals(10, repository.snapshot().schemaVersion)
        assertEquals(listOf("吃", "飲料"), repository.snapshot().quickNames)
        assertEquals(emptyList<String>(), SnapshotChecks.compare(oldBackup, repository.snapshot()))

        repository.mutate { it.copy(quickNames = emptyList()) }
        assertEquals(emptyList<String>(), repository.snapshot().quickNames)
        database.close()
        repository = LedgerRepository::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(context)
        database = LedgerRepository::class.java.getDeclaredField("db")
            .apply { isAccessible = true }.get(repository) as FinanceDatabase
        assertEquals(emptyList<String>(), repository.snapshot().quickNames)
        assertEquals(oldBackup.transactions, repository.snapshot().transactions)
    }

    @Test fun quickNameChangesAfterPreviewRejectStaleRestoreAndFailedWriteRollsBackNames() = runBlocking {
        val previous = fixture("before")
        repository.replace(previous, requireEmpty = true)
        val preview = repository.snapshot()
        repository.mutate { it.copy(quickNames = listOf("飲料", "吃")) }
        expectFailure<IllegalArgumentException> {
            repository.replace(fixture("imported"), requireEmpty = false, expectedCurrent = preview)
        }
        assertEquals(listOf("飲料", "吃"), repository.snapshot().quickNames)
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_test_preferences BEFORE INSERT ON ledger_preferences " +
                "BEGIN SELECT RAISE(ABORT, 'injected preferences failure'); END"
        )
        expectFailure<Exception> { repository.replace(fixture("imported"), requireEmpty = false) }
        assertEquals(previous.transactions, repository.snapshot().transactions)
        assertEquals(listOf("飲料", "吃"), repository.snapshot().quickNames)
    }

    @Test fun invalidImportDoesNotModifyLedgerOrOverwriteSafetyCopy() = runBlocking {
        val previous = fixture("before")
        val olderSafety = fixture("older")
        repository.replace(previous, requireEmpty = true)
        safety.save(olderSafety)
        val invalid = fixture("imported").let { it.copy(transactions = it.transactions + it.transactions.first()) }

        expectFailure<IllegalArgumentException> {
            repository.replace(invalid, requireEmpty = false, beforeReplace = safety::save)
        }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(previous, repository.snapshot()))
        assertEquals(emptyList<String>(), SnapshotChecks.compare(olderSafety, safety.read()))
    }

    @Test fun writeFailureAfterClearingTablesRollsBackEveryTable() = runBlocking {
        val previous = fixture("before")
        val imported = fixture("imported")
        repository.replace(previous, requireEmpty = true)
        // Fail only after replace has deleted rows and inserted the new account/category rows.
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_test_transaction BEFORE INSERT ON transactions " +
                "WHEN NEW.id = 'imported-expense' BEGIN SELECT RAISE(ABORT, 'injected write failure'); END"
        )

        expectFailure<Exception> {
            repository.replace(imported, requireEmpty = false, beforeReplace = safety::save)
        }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(previous, repository.snapshot()))
        assertEquals(emptyList<String>(), SnapshotChecks.compare(previous, safety.read()))
    }

    @Test fun failedSafetySaveAbortsBeforeReplacingLedger() = runBlocking {
        val previous = fixture("before")
        repository.replace(previous, requireEmpty = true)

        expectFailure<IllegalStateException> {
            repository.replace(fixture("imported"), requireEmpty = false, beforeReplace = {
                throw IllegalStateException("simulated storage failure")
            })
        }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(previous, repository.snapshot()))
        assertFalse(safety.exists())
    }

    @Test fun changedLedgerAfterPreviewRejectsRestoreWithoutOverwritingSafety() = runBlocking {
        val previous = fixture("before")
        val oldSafety = fixture("older")
        repository.replace(previous, requireEmpty = true)
        safety.save(oldSafety)
        val previewCurrent = repository.snapshot()
        repository.mutate { current ->
            current.copy(transactions = current.transactions.map { it.copy(amountMinor = 975) })
        }
        val edited = repository.snapshot()

        val failure = expectFailure<IllegalArgumentException> {
            repository.replace(fixture("imported"), requireEmpty = false, expectedCurrent = previewCurrent, beforeReplace = safety::save)
        }

        assertTrue(failure.message.orEmpty().contains("預覽後帳本已變更"))
        assertEquals(emptyList<String>(), SnapshotChecks.compare(edited, repository.snapshot()))
        assertEquals(emptyList<String>(), SnapshotChecks.compare(oldSafety, safety.read()))
    }

    @Test fun firstImportCannotOverwriteExistingTransactions() = runBlocking {
        val previous = fixture("before")
        repository.replace(previous, requireEmpty = true)

        expectFailure<IllegalArgumentException> {
            repository.replace(fixture("imported"), requireEmpty = true, beforeReplace = safety::save)
        }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(previous, repository.snapshot()))
        assertFalse(safety.exists())
    }

    @Test fun concurrentMutationsKeepEveryTransactionAndRecalculateExactBalance() = runBlocking {
        val starting = fixture("before").copy(transactions = emptyList())
        repository.replace(starting, requireEmpty = true)

        coroutineScope {
            (1..24).map { index ->
                async(Dispatchers.Default) {
                    repository.mutate { current ->
                        current.copy(transactions = current.transactions + Transaction(
                            id = "income-$index", date = "2026-10-14", type = TransactionType.INCOME,
                            title = "收入 $index", amountMinor = index.toLong(), toAccountId = "before-bank"
                        ))
                    }
                }
            }.awaitAll()
        }

        val actual = repository.snapshot()
        assertEquals(24, actual.transactions.size)
        assertEquals(24, actual.transactions.map { it.id }.toSet().size)
        assertEquals(100_300L, Ledger.balances(actual).getValue("before-bank"))
        assertEquals(300L, Ledger.monthSummary(actual, "2026-10").incomeMinor)
    }

    @Test fun backupSnapshotsNeverMixTablesDuringConcurrentReplacement() = runBlocking {
        val before = fixture("before")
        val after = fixture("after")
        repository.replace(before, requireEmpty = true)

        coroutineScope {
            val writer = async(Dispatchers.Default) {
                repeat(12) { repository.replace(if (it % 2 == 0) after else before, requireEmpty = false) }
            }
            val reader = async(Dispatchers.Default) {
                repeat(36) {
                    val snapshot = repository.snapshot()
                    assertEquals(emptyList<String>(), Ledger.validate(snapshot))
                    assertTrue(
                        "Backup snapshot must contain one whole committed ledger",
                        SnapshotChecks.compare(before, snapshot).isEmpty() || SnapshotChecks.compare(after, snapshot).isEmpty()
                    )
                }
            }
            writer.await()
            reader.await()
        }
    }

    @Test fun modifiedSafetyCiphertextIsRejectedBeforeItCanBecomeACandidate() {
        safety.save(fixture("before"))
        val file = File(context.noBackupFilesDir, "before-restore.enc")
        val bytes = file.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        file.writeBytes(bytes)

        val result = runCatching { safety.read() }
        assertTrue(result.isFailure)
        assertNotNull(result.exceptionOrNull())
    }

    @Test fun oversizedSafetySaveKeepsThePreviousReadableCheckpoint() = runBlocking {
        val previous = fixture("before")
        safety.save(previous)
        val oversized = fixture("large").let { snapshot ->
            snapshot.copy(transactions = snapshot.transactions.map { it.copy(note = "x".repeat(8 * 1024 * 1024)) })
        }

        expectFailure<IllegalArgumentException> { safety.save(oversized) }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(previous, safety.read()))
    }

    private fun fixture(prefix: String): LedgerSnapshot = LedgerSnapshot(
        accounts = listOf(Account("$prefix-bank", "$prefix 銀行", AccountKind.BANK, openingMinor = 100_000)),
        categories = listOf(Category("$prefix-food", "生活", "餐飲")),
        transactions = listOf(Transaction(
            id = "$prefix-expense", date = "2026-10-14", type = TransactionType.EXPENSE,
            title = "$prefix 午餐", amountMinor = 125, fromAccountId = "$prefix-bank",
            categoryId = "$prefix-food", note = "保留備註", source = mapOf("originalId" to "$prefix-source")
        )),
        favorites = listOf(Favorite("$prefix-favorite", "午餐", fromAccountId = "$prefix-bank", categoryId = "$prefix-food"))
    )

    private suspend inline fun <reified T : Throwable> expectFailure(crossinline block: suspend () -> Unit): T {
        val failure = try { block(); null } catch (error: Throwable) { error }
        assertNotNull("Expected ${T::class.java.simpleName}", failure)
        assertTrue("Expected ${T::class.java.simpleName}, got $failure", failure is T)
        return failure as T
    }

    private class IsolatedContext(base: Context) : ContextWrapper(base) {
        private val prefix = "ledger-instrumentation-${UUID.randomUUID()}-"
        private val safetyDirectory = File(base.noBackupFilesDir, prefix).apply { check(mkdirs()) }
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = safetyDirectory
        override fun getDatabasePath(name: String): File = baseContext.getDatabasePath(prefix + name)
        override fun deleteDatabase(name: String): Boolean = baseContext.deleteDatabase(prefix + name)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
            baseContext.openOrCreateDatabase(prefix + name, mode, factory)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
            baseContext.openOrCreateDatabase(prefix + name, mode, factory, errorHandler)
    }
}
