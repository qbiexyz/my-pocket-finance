package com.qbiexyz.mypocketfinance.data

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.backup.BackupCrypto
import com.qbiexyz.mypocketfinance.backup.BackupManager
import com.qbiexyz.mypocketfinance.core.*
import java.io.File
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Debug-only synthetic data in a uniquely named database; never accesses GitHub or finance.db. */
@RunWith(AndroidJUnit4::class)
class PlanningPersistenceTest {
    private lateinit var context: IsolatedContext
    private lateinit var repository: LedgerRepository
    private lateinit var database: FinanceDatabase
    private val today = LocalDate.of(2026, 10, 14)

    @Before fun setUp() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", target.packageName)
        assertFalse("Tests must run without GitHub credentials", BackupManager(target).connected())
        context = IsolatedContext(target)
        openRepository()
    }

    @After fun tearDown() {
        if (::database.isInitialized) database.close()
        if (::context.isInitialized) context.deleteDatabase("finance.db")
    }

    @Test fun versionTwoMigrationPreservesEveryOriginalFinancialPayloadAndQuickName() = runBlocking {
        val original = basicFixture().copy(schemaVersion = 2)
        context.openOrCreateDatabase("finance.db", Context.MODE_PRIVATE, null).use { legacy ->
            legacy.execSQL("CREATE TABLE accounts (id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE TABLE categories (id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE TABLE transactions (id TEXT NOT NULL, date TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE INDEX index_transactions_date ON transactions (date)")
            legacy.execSQL("CREATE TABLE favorites (id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE TABLE ledger_version (id INTEGER NOT NULL, value INTEGER NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE TABLE ledger_preferences (id INTEGER NOT NULL, quickNames TEXT NOT NULL, PRIMARY KEY(id))")
            original.accounts.forEach { legacy.execSQL("INSERT INTO accounts VALUES (?, ?)", arrayOf(it.id, LedgerJson.format.encodeToString(it))) }
            original.categories.forEach { legacy.execSQL("INSERT INTO categories VALUES (?, ?)", arrayOf(it.id, LedgerJson.format.encodeToString(it))) }
            original.transactions.forEach { legacy.execSQL("INSERT INTO transactions VALUES (?, ?, ?)", arrayOf(it.id, it.date, LedgerJson.format.encodeToString(it))) }
            original.favorites.forEach { legacy.execSQL("INSERT INTO favorites VALUES (?, ?)", arrayOf(it.id, LedgerJson.format.encodeToString(it))) }
            legacy.execSQL("INSERT INTO ledger_version VALUES (1, 1)")
            legacy.execSQL("INSERT INTO ledger_preferences VALUES (1, ?)", arrayOf(LedgerJson.format.encodeToString(original.quickNames)))
            legacy.version = 2
        }

        val migrated = repository.snapshot()

        assertEquals(7, database.openHelper.readableDatabase.version)
        assertEquals(CURRENT_LEDGER_VERSION, migrated.schemaVersion)
        assertEquals(PlanningData(), migrated.planning)
        assertEquals(emptyList<String>(), SnapshotChecks.compare(original, migrated))
        assertEquals(Ledger.balances(original), Ledger.balances(migrated))
        val expectedRows = mapOf(
            "accounts" to original.accounts.associate { it.id to LedgerJson.format.encodeToString(it) },
            "categories" to original.categories.associate { it.id to LedgerJson.format.encodeToString(it) },
            "transactions" to original.transactions.associate { it.id to LedgerJson.format.encodeToString(it) },
            "favorites" to original.favorites.associate { it.id to LedgerJson.format.encodeToString(it) }
        )
        expectedRows.forEach { (table, expected) ->
            database.openHelper.readableDatabase.query("SELECT id, payload FROM $table").use { cursor ->
                val actual = mutableMapOf<String, String>()
                while (cursor.moveToNext()) actual[cursor.getString(0)] = cursor.getString(1)
                assertEquals("Migration changed $table payloads", expected, actual)
            }
        }
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM ledger_planning").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
    }

    @Test fun everyPlanningFieldSurvivesReopenAndEncryptedBackupRoundTrip() = runBlocking {
        val expected = fullFixture()
        repository.replace(expected, requireEmpty = true)
        database.close()
        openRepository()
        val saved = repository.snapshot()
        assertEquals(emptyList<String>(), SnapshotChecks.compare(expected, saved))
        assertEquals(expected.planning, saved.planning)

        val decoded = encryptedRoundTrip(saved)
        assertEquals(emptyList<String>(), SnapshotChecks.compare(expected, decoded))
        repository.replace(basicFixture(), requireEmpty = false)
        repository.replace(decoded, requireEmpty = false)
        assertEquals(expected.planning, repository.snapshot().planning)
        assertEquals(Ledger.balances(expected), Ledger.balances(repository.snapshot()))
    }

    @Test fun linkPersistsAcrossReopenAndRestoreWithoutRewritingTheTransaction() = runBlocking {
        val original = withRule().let { it.copy(transactions = listOf(it.transactions.single().copy(date = "2026-09-15"))) }
        val due = Planning.pending(original, today).first()
        val review = RecurringPayments(original, today).candidates(due).single()
        repository.replace(original, requireEmpty = true)
        repository.mutate { Planning.link(it, due, review, today) }
        expectFailure<IllegalArgumentException> { repository.mutate { Planning.link(it, due, review, today) } }
        database.close()
        openRepository()
        val reopened = repository.snapshot()
        val occurrence = reopened.planning.occurrences.single()
        assertEquals(OccurrenceStatus.LINKED, occurrence.status)
        assertEquals("original", occurrence.transactionId)
        assertEquals(original.transactions, reopened.transactions)
        repository.replace(encryptedRoundTrip(reopened), requireEmpty = false)
        assertEquals(reopened.planning, repository.snapshot().planning)
        repository.mutate { Planning.unlink(it, occurrence) }
        val after = repository.snapshot()
        assertEquals(original.transactions, after.transactions)
        assertEquals(original.planning, after.planning)
        assertEquals(Ledger.balances(original), Ledger.balances(after))
    }

    @Test fun concurrentCardPaymentAndRestoreUseTheSameRepaymentOnce() = runBlocking {
        val setup = CardBillingSetup("card", "bank", 20, 5)
        val base = basicFixture().let { it.copy(accounts = it.accounts + Account("card", "合成信用卡", AccountKind.CREDIT)) }
        val bill = CardStatements.template(setup, java.time.YearMonth.of(2026, 10)).copy(actualMinor = 12_345)
        val due = LocalDate.parse(bill.dueDate)
        val saved = CardStatements.saveBill(CardStatements.saveSetup(base, setup), bill, null)
        repository.replace(saved, requireEmpty = true)
        val review = CardPaymentReview(emptyList(), emptyList())
        coroutineScope {
            List(2) { async { repository.mutate { CardStatements.confirm(it, bill, review, due) } } }.awaitAll()
        }
        database.close()
        openRepository()
        val restored = encryptedRoundTrip(repository.snapshot())
        repository.replace(restored, requireEmpty = false)
        repository.mutate { CardStatements.confirm(it, bill, review, due) }
        val result = repository.snapshot()
        val payment = result.transactions.single { it.type == TransactionType.REPAYMENT }
        assertEquals(12_345L, payment.amountMinor)
        assertEquals(listOf(payment.id), result.planning.cardBills.single().repaymentIds)
        assertEquals(setup, result.planning.cardSetup)
    }

    @Test fun legacyMpfWithoutPlanningRestoresWithEmptyPlanningAndOriginalMoney() = runBlocking {
        repository.replace(fullFixture(), requireEmpty = true)
        val legacy = basicFixture().copy(schemaVersion = 2)
        val oldJson = JsonObject(LedgerJson.format.parseToJsonElement(LedgerJson.format.encodeToString(legacy))
            .jsonObject.filterKeys { it != "planning" }).toString()
        val password = "synthetic-test-backup".toCharArray()
        val restored = try {
            val encrypted = BackupCrypto.encrypt(oldJson.toByteArray(Charsets.UTF_8), password)
            val plaintext = BackupCrypto.decrypt(encrypted, password)
            try { LedgerJson.format.decodeFromString<LedgerSnapshot>(plaintext.toString(Charsets.UTF_8)) }
            finally { plaintext.fill(0) }
        } finally { password.fill('\u0000') }

        repository.replace(restored, requireEmpty = false)

        val actual = repository.snapshot()
        assertEquals(CURRENT_LEDGER_VERSION, actual.schemaVersion)
        assertEquals(PlanningData(), actual.planning)
        assertEquals(emptyList<String>(), SnapshotChecks.compare(legacy, actual))
        assertEquals(Ledger.balances(legacy), Ledger.balances(actual))
    }

    @Test fun failedPlanningWriteRollsBackConfirmationAndEveryFinancialRow() = runBlocking {
        val starting = withRule()
        repository.replace(starting, requireEmpty = true)
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_test_planning BEFORE INSERT ON ledger_planning " +
                "BEGIN SELECT RAISE(ABORT, 'injected planning failure'); END"
        )

        expectFailure<Exception> {
            repository.mutate { Planning.confirm(it, "rent", "2026-09-14", 8_500, "2026-10-14", today) }
        }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(starting, repository.snapshot()))
        assertEquals(0, repository.snapshot().planning.occurrences.size)
        assertEquals(Ledger.balances(starting), Ledger.balances(repository.snapshot()))
    }

    @Test fun planningOnlyChangeRejectsStaleRestoreWithoutReplacingLedger() = runBlocking {
        repository.replace(withRule(), requireEmpty = true)
        val preview = repository.snapshot()
        repository.mutate { Planning.saveBudget(it, MonthlyBudget("budget", "2026-10", limitMinor = 30_000)) }
        val changed = repository.snapshot()

        expectFailure<IllegalArgumentException> {
            repository.replace(basicFixture(), requireEmpty = false, expectedCurrent = preview)
        }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(changed, repository.snapshot()))
    }

    @Test fun concurrentConfirmationCommitsExactlyOneOccurrenceAndOneTransaction() = runBlocking {
        val original = withRule()
        repository.replace(original, requireEmpty = true)
        val attempts = coroutineScope {
            (1..2).map {
                async(Dispatchers.Default) {
                    runCatching { repository.mutate { Planning.confirm(it, "rent", "2026-09-14", 8_500, "2026-09-14", today) } }
                }
            }.awaitAll()
        }

        val actual = repository.snapshot()
        assertEquals(1, attempts.count { it.isSuccess })
        assertEquals(1, attempts.count { it.isFailure })
        assertEquals(1, actual.planning.occurrences.size)
        assertEquals(original.transactions.size + 1, actual.transactions.size)
        assertEquals(Ledger.balances(original).getValue("bank") - 8_500L, Ledger.balances(actual).getValue("bank"))
    }

    @Test fun deletingConfirmedTransactionDoesNotLoseOccurrenceProtectionAfterRestore() = runBlocking {
        val confirmed = Planning.confirm(withRule(), "rent", "2026-09-14", 8_500, "2026-09-14", today)
        repository.replace(confirmed, requireEmpty = true)
        val confirmedId = confirmed.planning.occurrences.single().transactionId
        repository.mutate { it.copy(transactions = it.transactions.filterNot { transaction -> transaction.id == confirmedId }) }
        val restored = encryptedRoundTrip(repository.snapshot())
        repository.replace(restored, requireEmpty = false)
        database.close()
        openRepository()

        expectFailure<IllegalArgumentException> {
            repository.mutate { Planning.confirm(it, "rent", "2026-09-14", 8_500, "2026-09-14", today) }
        }

        assertEquals(basicFixture().transactions.map { it.id }, repository.snapshot().transactions.map { it.id })
        assertEquals(confirmed.planning.occurrences, repository.snapshot().planning.occurrences)
    }

    @Test fun reconciliationLargerThanCursorWindowSurvivesChineseUtf8ChunkBoundaries() = runBlocking {
        val original = basicFixture()
        val rows = listOf(CheckedMovement("opening", MovementKind.OPENING, "", "", 100_000)) + List(2700) { i ->
            CheckedMovement("t:$i", MovementKind.EXPENSE, "2026-09-01", "交割對帳💱".repeat(50) + i, -125)
        }
        val record = Reconciliation("big", "bank", "2026-09-02T00:00:00Z", rows.sumOf { it.amountMinor }, 0,
            Planning.fingerprint(original, "bank"), rows)
        val expected = original.copy(planning = PlanningData(reconciliations = listOf(record)))
        val bytes = LedgerJson.format.encodeToString(expected.planning).toByteArray()
        assertTrue(bytes.size > 2 * 1024 * 1024)
        repository.replace(expected, requireEmpty = true)
        database.close()
        openRepository()
        assertEquals(expected.planning, repository.snapshot().planning)
    }

    private fun basicFixture() = LedgerSnapshot(
        accounts = listOf(Account("bank", "合成銀行", AccountKind.BANK, 100_000), Account("cash", "合成現金", AccountKind.CASH, 5_000)),
        categories = listOf(Category("home", "居住", "租金")),
        transactions = listOf(Transaction("original", "2026-09-01", TransactionType.EXPENSE, "合成交易", 125,
            fromAccountId = "bank", categoryId = "home", note = "原始備註", source = mapOf("originalId" to "synthetic-id"))),
        favorites = listOf(Favorite("favorite", "合成常用", fromAccountId = "cash", categoryId = "home")),
        quickNames = listOf("交通", "飲料")
    )

    private fun withRule() = Planning.saveRule(basicFixture(), RecurringRule(
        "rent", "合成租金", TransactionType.EXPENSE, 8_000, "bank", "home", "2026-09-14", RecurrenceFrequency.MONTHLY
    ))

    private fun fullFixture(): LedgerSnapshot {
        var snapshot = Planning.confirm(withRule(), "rent", "2026-09-14", 8_500, "2026-09-14", today)
        snapshot = Planning.skip(snapshot, "rent", "2026-10-14", today)
        snapshot = Planning.saveBudget(snapshot, MonthlyBudget("total", "2026-10", limitMinor = 30_000))
        snapshot = Planning.saveBudget(snapshot, MonthlyBudget("home-budget", "2026-10", "居住", 15_000))
        snapshot = Planning.saveGoal(snapshot, SavingsGoal("goal", "合成目標", 50_000, "2027-01-31"))
        snapshot = Planning.allocate(snapshot, "goal", 12_300)
        return Planning.reconcile(snapshot, "bank", 91_000, Planning.fingerprint(snapshot, "bank"))
    }

    private fun encryptedRoundTrip(snapshot: LedgerSnapshot): LedgerSnapshot {
        val password = "synthetic-test-backup".toCharArray()
        val plaintext = LedgerJson.format.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
        return try {
            val encrypted = BackupCrypto.encrypt(plaintext, password)
            val decoded = BackupCrypto.decrypt(encrypted, password)
            try { LedgerJson.format.decodeFromString(decoded.toString(Charsets.UTF_8)) }
            finally { decoded.fill(0) }
        } finally { plaintext.fill(0); password.fill('\u0000') }
    }

    private fun openRepository() {
        repository = LedgerRepository::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(context)
        database = LedgerRepository::class.java.getDeclaredField("db")
            .apply { isAccessible = true }.get(repository) as FinanceDatabase
    }

    private suspend inline fun <reified T : Throwable> expectFailure(crossinline block: suspend () -> Unit) {
        val failure = try { block(); null } catch (error: Throwable) { error }
        assertTrue("Expected ${T::class.java.simpleName}, got $failure", failure is T)
    }

    private class IsolatedContext(base: Context) : ContextWrapper(base) {
        private val prefix = "planning-instrumentation-${UUID.randomUUID()}-"
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = baseContext.getDatabasePath(prefix + name)
        override fun deleteDatabase(name: String): Boolean = baseContext.deleteDatabase(prefix + name)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
            baseContext.openOrCreateDatabase(prefix + name, mode, factory)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
            baseContext.openOrCreateDatabase(prefix + name, mode, factory, errorHandler)
    }
}
