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
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic ledgers only, with isolated Room files and encrypted safety checkpoints. */
@RunWith(AndroidJUnit4::class)
class TrashPersistenceTest {
    private lateinit var context: IsolatedContext
    private lateinit var repository: LedgerRepository
    private lateinit var database: FinanceDatabase
    private lateinit var safety: SafetyStore
    private val stamp = "2026-10-14T02:03:04Z"

    @Before fun setUp() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", target.packageName)
        assertFalse("Tests must run without GitHub credentials", BackupManager(target).connected())
        context = IsolatedContext(target)
        safety = SafetyStore(context)
        openRepository()
    }

    @After fun tearDown() {
        if (::database.isInitialized) database.close()
        if (::context.isInitialized) {
            context.deleteDatabase("finance.db")
            context.noBackupFilesDir.deleteRecursively()
        }
    }

    @Test fun versionThreeMigrationAddsOnlyTrashAndPreservesEveryExistingPayload() = runBlocking {
        val original = legacyFixture(3).copy(planning = PlanningData(
            budgets = listOf(MonthlyBudget("budget", "2026-10", limitMinor = 20_000)),
            goals = listOf(SavingsGoal("goal", "合成目標", 50_000, allocatedMinor = 2_000))
        ))
        val expected = linkedMapOf(
            "accounts" to original.accounts.associate { it.id to LedgerJson.format.encodeToString(it) },
            "categories" to original.categories.associate { it.id to LedgerJson.format.encodeToString(it) },
            "transactions" to original.transactions.associate { it.id to legacyTransactionJson(it) },
            "favorites" to original.favorites.associate { it.id to LedgerJson.format.encodeToString(it) },
            "ledger_planning" to mapOf("1" to LedgerJson.format.encodeToString(original.planning))
        )
        context.openOrCreateDatabase("finance.db", Context.MODE_PRIVATE, null).use { legacy ->
            legacy.execSQL("CREATE TABLE accounts (id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE TABLE categories (id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE TABLE transactions (id TEXT NOT NULL, date TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE INDEX index_transactions_date ON transactions (date)")
            legacy.execSQL("CREATE TABLE favorites (id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE TABLE ledger_version (id INTEGER NOT NULL, value INTEGER NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE TABLE ledger_preferences (id INTEGER NOT NULL, quickNames TEXT NOT NULL, PRIMARY KEY(id))")
            legacy.execSQL("CREATE TABLE ledger_planning (id INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            expected.forEach { (table, rows) ->
                rows.forEach { (id, payload) ->
                    if (table == "transactions") legacy.execSQL("INSERT INTO transactions VALUES (?, ?, ?)", arrayOf(id, "2026-10-14", payload))
                    else legacy.execSQL("INSERT INTO $table VALUES (?, ?)", arrayOf(id, payload))
                }
            }
            legacy.execSQL("INSERT INTO ledger_version VALUES (1, 123)")
            legacy.execSQL("INSERT INTO ledger_preferences VALUES (1, ?)", arrayOf(LedgerJson.format.encodeToString(original.quickNames)))
            legacy.version = 3
        }

        val migrated = repository.snapshot()

        assertEquals(7, database.openHelper.readableDatabase.version)
        assertEquals(CURRENT_LEDGER_VERSION, migrated.schemaVersion)
        assertTrue(migrated.trash.isEmpty())
        assertEquals(emptyList<String>(), SnapshotChecks.compare(original, migrated))
        expected.forEach { (table, rows) -> assertEquals("Migration rewrote $table", rows, payloads(table)) }
        assertEquals(123L, revision())
        assertTrue(payloads("ledger_trash").isEmpty())
    }

    @Test fun splitAndTrashFieldsSurviveReopenEncryptedBackupAndExactRestore() = runBlocking {
        val original = fixture()
        val deletedAt = Instant.now().minus(5, ChronoUnit.DAYS)
        val expected = Trash.delete(original, "bank-split", deletedAt)
        repository.replace(expected, requireEmpty = true)
        database.close()
        openRepository()
        val saved = repository.snapshot()
        assertEquals(emptyList<String>(), SnapshotChecks.compare(expected, saved))

        val decoded = encryptedRoundTrip(saved)
        repository.replace(LedgerSnapshot(), requireEmpty = false)
        repository.replace(decoded, requireEmpty = false)
        assertEquals(expected.trash, repository.snapshot().trash)
        assertEquals(expected.transactions.associateBy { it.id }, repository.snapshot().transactions.associateBy { it.id })
        assertEquals(deletedAt.toString(), repository.snapshot().trash.single().deletedAt)
        assertEquals(Ledger.balances(expected), Ledger.balances(repository.snapshot()))

        repository.mutate { Trash.restore(it, "bank-split") }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(original, repository.snapshot()))
        assertEquals(original.transactions.single { it.id == "bank-split" }, repository.snapshot().transactions.single { it.id == "bank-split" })
    }

    @Test fun investmentHistorySurvivesReopenEncryptedRestoreAndRejectedHistoricalEdit() = runBlocking {
        val buy = InvestmentEvent("buy", "2026-01-10", InvestmentKind.BUY, "0050", shares = 3, priceMinor = 500, bankAccountId = "bank")
        val sale = buy.copy(id = "sell", kind = InvestmentKind.SELL, shares = 2, priceMinor = 650, feeMinor = 20)
        val original = fixture().copy(investments = listOf(buy, sale))
        repository.replace(original, requireEmpty = true)
        database.close()
        openRepository()
        val backup = encryptedRoundTrip(repository.snapshot())
        assertEquals(original.investments, backup.investments)
        assertEquals(Investments.portfolio(original), Investments.portfolio(backup))
        expectFailure<IllegalArgumentException> { repository.mutate { it.copy(investments = listOf(sale)) } }
        assertEquals(original.investments, repository.snapshot().investments)
        repository.replace(fixture().copy(schemaVersion = 5), requireEmpty = false)
        assertTrue(repository.snapshot().investments.isEmpty())
        repository.replace(backup, requireEmpty = false)
        assertEquals(emptyList<String>(), SnapshotChecks.compare(original, repository.snapshot()))
    }

    @Test fun regularUsTradeConfirmsOnceAndRestoresWithoutStartingTaiwanQuotes() = runBlocking {
        val tradeDay = LocalDate.parse("2026-12-01")
        val account = Account("esun", "玉山證券", AccountKind.BANK, openingMinor = 1_000_000L)
        val pending = InvestmentEvent("fill", tradeDay.toString(), InvestmentKind.BUY, "AAPL", shares = 1,
            priceMinor = 12_000, bankAccountId = account.id, us = UsTradeDetails())
        val original = LedgerSnapshot(accounts = listOf(account), investments = listOf(pending))
        repository.replace(original, requireEmpty = true)
        repository.activateClosingPrices(tradeDay)
        assertTrue(repository.pendingCloseRanges(tradeDay.plusDays(3)).isEmpty())
        assertEquals(tradeDay.toString(), repository.snapshot().closeHistory.startedOn)
        val usRange = repository.pendingCloseRanges(tradeDay.plusDays(1), usMarket = true).single()
        val price = UsClose("AAPL", tradeDay.toString(), 12_100, "32.1", tradeDay.minusDays(1).toString())
        assertTrue(repository.saveCloseRanges(listOf(usRange.copy(through = tradeDay)), emptyList(), listOf(price)))
        assertFalse(repository.saveCloseRanges(listOf(usRange.copy(through = tradeDay)), emptyList(), listOf(price)))
        assertEquals(account.openingMinor, Ledger.balancesAsOf(repository.snapshot(), tradeDay).getValue(account.id))
        val actual = pending.copy(settlementDate = tradeDay.plusDays(1).toString(), us = UsTradeDetails(settledTwdMinor = 386_000))
        val batch = listOf(UsSettlementConfirmation(pending, 386_000, tradeDay.plusDays(1)))
        repository.mutate { confirmUsSettlements(it, batch) }
        val repeated = runCatching { repository.mutate { confirmUsSettlements(it, batch) } }
        assertTrue(repeated.exceptionOrNull() is IllegalArgumentException)
        database.close()
        openRepository()
        val backup = encryptedRoundTrip(repository.snapshot())
        repository.replace(LedgerSnapshot(), requireEmpty = false)
        repository.replace(backup, requireEmpty = true)
        val result = repository.snapshot()
        assertEquals(listOf(actual), result.investments)
        assertEquals(listOf(price), result.closeHistory.usPrices)
        assertEquals(account.openingMinor, Ledger.balancesAsOf(result, tradeDay).getValue(account.id))
        assertEquals(614_000L, Ledger.balancesAsOf(result, tradeDay.plusDays(1)).getValue(account.id))
        assertTrue(Ledger.validate(result.copy(schemaVersion = 8)).isNotEmpty())
    }

    @Test fun legacyEncryptedVersionsOneTwoAndThreeRestoreWithoutNewFields() = runBlocking {
        for (version in 1..3) {
            val legacy = legacyFixture(version)
            val json = legacySnapshotJson(legacy)
            assertFalse(json.contains("\"splits\""))
            assertFalse(json.contains("\"trash\""))
            val restored = encryptedJsonRoundTrip(json)

            repository.replace(restored, requireEmpty = false)

            val actual = repository.snapshot()
            assertEquals(CURRENT_LEDGER_VERSION, actual.schemaVersion)
            assertTrue(actual.trash.isEmpty())
            assertTrue(actual.transactions.all { it.splits.isEmpty() })
            assertEquals(emptyList<String>(), SnapshotChecks.compare(legacy, actual))
            assertEquals(Ledger.balances(legacy), Ledger.balances(actual))
        }
    }

    @Test fun offlineActivationSurvivesRestartWithoutChangingAnAccountOnlyBackup() = runBlocking {
        val begin = LocalDate.parse("2026-11-24")
        val received = fixture()
        repository.replace(received, requireEmpty = true)
        repository.activateClosingPrices(begin)
        assertTrue(SnapshotChecks.compare(received, repository.snapshot()).isEmpty())
        database.close()
        openRepository()
        val buy = InvestmentEvent("new-buy", begin.toString(), InvestmentKind.BUY, "0050",
            shares = 1, priceMinor = 9000, bankAccountId = "bank")
        repository.mutate { it.copy(investments = listOf(buy)) }
        repository.activateClosingPrices(begin.plusDays(3))
        assertEquals(begin.toString(), repository.snapshot().closeHistory.startedOn)
        assertEquals(begin, repository.pendingCloseRanges(begin.plusDays(3)).single().from)
    }

    @Test fun closingHistorySurvivesRestoreWithCoverageAndRejectsStaleRequests() = runBlocking {
        val begin = LocalDate.parse("2026-11-24")
        val end = begin.plusDays(1)
        val buy = InvestmentEvent("buy", begin.toString(), InvestmentKind.BUY, "0050", shares = 2,
            priceMinor = 500, bankAccountId = "bank")
        val original = fixture().copy(investments = listOf(buy))
        repository.replace(original, requireEmpty = true)
        repository.activateClosingPrices(begin)
        val request = repository.pendingCloseRanges(end).single()
        val price = OfficialClose("0050", begin.toString(), 600, CloseMarket.TWSE)
        assertTrue(repository.saveCloseRange(request.copy(through = begin), listOf(price)))
        val emptyDay = repository.pendingCloseRanges(end).single()
        assertEquals(end, emptyDay.from)
        assertTrue(repository.saveCloseRange(emptyDay, emptyList()))
        assertFalse(repository.saveCloseRange(request, listOf(price)))
        val backup = encryptedRoundTrip(repository.snapshot())
        assertEquals(listOf(price), backup.closeHistory.prices)
        assertEquals(listOf(CloseCoverage("0050", begin.toString(), end.toString())), backup.closeHistory.coverage)
        assertEquals(Ledger.balances(original), Ledger.balances(backup))

        val next = repository.pendingCloseRanges(end.plusDays(1)).single()
        repository.replace(original.copy(schemaVersion = 6), requireEmpty = false)
        assertFalse(repository.saveCloseRange(next, emptyList()))
        assertTrue(repository.snapshot().closeHistory.prices.isEmpty())
        repository.replace(backup, requireEmpty = false)
        database.close()
        openRepository()
        assertTrue(SnapshotChecks.compare(backup, repository.snapshot()).isEmpty())
        assertTrue(repository.pendingCloseRanges(end).isEmpty())

        val afterRestore = repository.pendingCloseRanges(end.plusDays(1)).single()
        repository.mutate { it.copy(investments = emptyList()) }
        assertFalse(repository.saveCloseRange(afterRestore, emptyList()))
    }

    @Test fun oldEncryptedBackupCannotResurrectExpiredTrashOrRestartRetention() = runBlocking {
        val deletedAt = Instant.now().minus(31, ChronoUnit.DAYS)
        val source = Trash.delete(fixture(), "bank-split", deletedAt)
        val backupJson = LedgerJson.format.encodeToString(source)
        val decoded = encryptedJsonRoundTrip(backupJson)
        assertEquals(source.trash, decoded.trash)

        repository.replace(decoded, requireEmpty = true)

        val actual = repository.snapshot()
        assertTrue(actual.trash.isEmpty())
        assertFalse(actual.transactions.any { it.id == "bank-split" })
        assertEquals(Ledger.balances(source), Ledger.balances(actual))
        assertEquals(backupJson, LedgerJson.format.encodeToString(source))
        expectFailure<IllegalArgumentException> { repository.mutate { Trash.restore(it, "bank-split") } }
        assertEquals(emptyList<String>(), SnapshotChecks.compare(actual, repository.snapshot()))
    }

    @Test fun accessPrunesOnlyTrashAndRevisionThenStopsWriting() = runBlocking {
        val original = fixture()
        val deleted = Trash.delete(original, "bank-split")
        repository.replace(deleted, requireEmpty = true)
        val expired = deleted.trash.single().copy(deletedAt = Instant.now().minus(31, ChronoUnit.DAYS).toString())
        database.ledger().trash(LedgerTrashRow(payload = LedgerJson.format.encodeToString(listOf(expired))))
        val before = listOf("accounts", "categories", "transactions", "favorites", "ledger_planning").associateWith(::payloads)
        val previousRevision = revision()
        forbidFinancialWrites()

        val pruned = repository.snapshot()

        assertTrue(pruned.trash.isEmpty())
        assertEquals(Ledger.balances(deleted), Ledger.balances(pruned))
        before.forEach { (table, rows) -> assertEquals(rows, payloads(table)) }
        val pruneRevision = revision()
        assertNotEquals(previousRevision, pruneRevision)
        repeat(3) { assertTrue(repository.pruneTrash().trash.isEmpty()) }
        assertEquals("A settled snapshot must not invalidate its flow again", pruneRevision, revision())
    }

    @Test fun failedPruneRevisionWriteRollsBackTrashWithoutTouchingMoney() = runBlocking {
        val deleted = Trash.delete(fixture(), "bank-split")
        repository.replace(deleted, requireEmpty = true)
        val expired = deleted.trash.single().copy(deletedAt = Instant.now().minus(31, ChronoUnit.DAYS).toString())
        database.ledger().trash(LedgerTrashRow(payload = LedgerJson.format.encodeToString(listOf(expired))))
        val originalTrash = payloads("ledger_trash")
        val originalTransactions = payloads("transactions")
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_test_revision BEFORE INSERT ON ledger_version BEGIN SELECT RAISE(ABORT, 'injected revision failure'); END"
        )

        expectFailure<Exception> { repository.snapshot() }

        assertEquals(originalTrash, payloads("ledger_trash"))
        assertEquals(originalTransactions, payloads("transactions"))
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_test_revision")
        assertTrue(repository.snapshot().trash.isEmpty())
    }

    @Test fun mutationSeesPrunedTrashAndCannotRetainAlreadyExpiredEntry() = runBlocking {
        val deleted = Trash.delete(fixture(), "bank-split")
        repository.replace(deleted, requireEmpty = true)
        val expired = deleted.trash.single().copy(deletedAt = Instant.now().minus(31, ChronoUnit.DAYS).toString())
        database.ledger().trash(LedgerTrashRow(payload = LedgerJson.format.encodeToString(listOf(expired))))

        repository.mutate {
            assertTrue("Expired trash must disappear before the edit is applied", it.trash.isEmpty())
            it.copy(quickNames = listOf("新名稱"), trash = listOf(expired))
        }

        assertTrue(repository.snapshot().trash.isEmpty())
        assertEquals(listOf("新名稱"), repository.snapshot().quickNames)
        assertEquals(Ledger.balances(deleted), Ledger.balances(repository.snapshot()))
    }

    @Test fun replaceAcceptsExpirySincePreviewAndSafetyContainsOnlyUnexpiredTrash() = runBlocking {
        val now = Instant.now()
        val deleted = Trash.delete(Trash.delete(fixture(), "bank-split", now.minus(5, ChronoUnit.DAYS)), "cash-split", now)
        repository.replace(deleted, requireEmpty = true)
        // Simulate a preview whose retention boundary passed before the user confirmed it.
        val preview = deleted.copy(trash = deleted.trash.map {
            if (it.transaction.id == "cash-split") it.copy(deletedAt = now.minus(31, ChronoUnit.DAYS).toString()) else it
        })
        database.ledger().trash(LedgerTrashRow(payload = LedgerJson.format.encodeToString(preview.trash)))
        repository.snapshot()

        repository.replace(legacyFixture(3), requireEmpty = false, expectedCurrent = preview, beforeReplace = safety::save)

        assertEquals(listOf("bank-split"), safety.read().trash.map { it.transaction.id })
        assertEquals(deleted.trash.first().deletedAt, safety.read().trash.single().deletedAt)
        assertEquals(emptyList<String>(), SnapshotChecks.compare(Trash.pruneExpired(preview), safety.read()))
    }

    @Test fun actualTrashEditAfterPreviewRejectsReplaceAndPreservesSafety() = runBlocking {
        val original = Trash.delete(fixture(), "bank-split")
        repository.replace(original, requireEmpty = true)
        safety.save(legacyFixture(3))
        val preview = repository.snapshot()
        repository.mutate { it.copy(trash = it.trash.map { entry -> entry.copy(transaction = entry.transaction.copy(note = "updated")) }) }
        val changed = repository.snapshot()

        expectFailure<IllegalArgumentException> {
            repository.replace(legacyFixture(3), requireEmpty = false, expectedCurrent = preview, beforeReplace = safety::save)
        }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(changed, repository.snapshot()))
        assertEquals(emptyList<String>(), SnapshotChecks.compare(legacyFixture(3), safety.read()))
    }

    @Test fun firstImportCannotOverwriteALedgerWhoseOnlyTransactionsAreRecoverable() = runBlocking {
        var deleted = fixture()
        for (transaction in deleted.transactions) deleted = Trash.delete(deleted, transaction.id)
        repository.replace(deleted, requireEmpty = true)

        expectFailure<IllegalArgumentException> { repository.replace(legacyFixture(3), requireEmpty = true, beforeReplace = safety::save) }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(deleted, repository.snapshot()))
        assertFalse(safety.exists())
    }

    @Test fun corruptExpiredImportIsRejectedBeforePruningAndBeforeSafetySave() = runBlocking {
        val before = fixture()
        repository.replace(before, requireEmpty = true)
        val deleted = Trash.delete(fixture(), "bank-split", Instant.now().minus(31, ChronoUnit.DAYS))
        val invalid = deleted.copy(trash = deleted.trash.map {
            it.copy(transaction = it.transaction.copy(splits = it.transaction.splits.map { part -> part.copy(amountMinor = 1) }))
        })

        expectFailure<IllegalArgumentException> { repository.replace(invalid, requireEmpty = false, beforeReplace = safety::save) }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(before, repository.snapshot()))
        assertFalse(safety.exists())
    }

    @Test fun trashWriteFailureRollsBackDeleteAndTransactionWriteFailureRollsBackRestore() = runBlocking {
        val original = fixture()
        repository.replace(original, requireEmpty = true)
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_test_trash BEFORE INSERT ON ledger_trash BEGIN SELECT RAISE(ABORT, 'injected trash failure'); END"
        )
        expectFailure<Exception> { repository.mutate { Trash.delete(it, "bank-split") } }
        assertEquals(emptyList<String>(), SnapshotChecks.compare(original, repository.snapshot()))
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_test_trash")
        repository.mutate { Trash.delete(it, "bank-split") }
        val deleted = repository.snapshot()
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_test_restored_transaction BEFORE INSERT ON transactions WHEN NEW.id = 'bank-split' " +
                "BEGIN SELECT RAISE(ABORT, 'injected restore failure'); END"
        )

        expectFailure<Exception> { repository.mutate { Trash.restore(it, "bank-split") } }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(deleted, repository.snapshot()))
        assertEquals(Ledger.balances(deleted), Ledger.balances(repository.snapshot()))
    }

    @Test fun concurrentRestoresCommitExactlyOneOriginalTransaction() = runBlocking {
        val original = fixture()
        repository.replace(Trash.delete(original, "bank-split"), requireEmpty = true)
        val attempts = coroutineScope {
            (1..2).map {
                async(Dispatchers.Default) { runCatching { repository.mutate { Trash.restore(it, "bank-split") } } }
            }.awaitAll()
        }

        assertEquals(1, attempts.count { it.isSuccess })
        assertEquals(1, attempts.count { it.isFailure })
        assertEquals(emptyList<String>(), SnapshotChecks.compare(original, repository.snapshot()))
    }

    @Test fun unsafeRestoreKeepsTrashAndAllFinancialRows() = runBlocking {
        val before = LedgerSnapshot(
            accounts = listOf(Account("bank", "合成銀行", AccountKind.BANK, Long.MAX_VALUE)),
            trash = listOf(DeletedTransaction(Transaction("overflow", "2026-10-14", TransactionType.INCOME,
                "合成收入", 1, toAccountId = "bank", createdAt = stamp, updatedAt = stamp), Instant.now().toString()))
        )
        repository.replace(before, requireEmpty = true)

        expectFailure<IllegalArgumentException> { repository.mutate { Trash.restore(it, "overflow") } }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(before, repository.snapshot()))
        assertEquals(Long.MAX_VALUE, Ledger.balances(repository.snapshot()).getValue("bank"))
    }

    @Test fun trashCountsTowardBackupSizeAndOversizedMutationLeavesLedgerUntouched() = runBlocking {
        val before = Trash.delete(fixture(), "bank-split")
        repository.replace(before, requireEmpty = true)

        val failure = expectFailure<IllegalArgumentException> {
            repository.mutate { snapshot -> snapshot.copy(trash = snapshot.trash.map {
                it.copy(transaction = it.transaction.copy(note = "x".repeat(BackupCrypto.MAX_PLAINTEXT_BYTES)))
            }) }
        }

        assertTrue(failure.message.orEmpty().contains("8 MiB"))
        assertEquals(emptyList<String>(), SnapshotChecks.compare(before, repository.snapshot()))
    }

    @Test fun confirmedRecurringTrashSurvivesBackupAndRestoreWithoutPostingAgain() = runBlocking {
        val today = LocalDate.of(2026, 10, 14)
        val withRule = Planning.saveRule(fixture(), RecurringRule("rent", "合成房租", TransactionType.EXPENSE,
            2_000, "bank", "food", "2026-10-14", RecurrenceFrequency.MONTHLY))
        val confirmed = Planning.confirm(withRule, "rent", "2026-10-14", 2_000, "2026-10-14", today)
        val transactionId = requireNotNull(confirmed.planning.occurrences.single().transactionId)
        repository.replace(Trash.delete(confirmed, transactionId), requireEmpty = true)
        repository.replace(encryptedRoundTrip(repository.snapshot()), requireEmpty = false)
        database.close()
        openRepository()
        repository.mutate { Trash.restore(it, transactionId) }

        expectFailure<IllegalArgumentException> {
            repository.mutate { Planning.confirm(it, "rent", "2026-10-14", 2_000, "2026-10-14", today) }
        }

        assertEquals(emptyList<String>(), SnapshotChecks.compare(confirmed, repository.snapshot()))
        assertEquals(confirmed.planning.occurrences, repository.snapshot().planning.occurrences)
    }

    private fun fixture() = LedgerSnapshot(
        accounts = listOf(Account("cash", "合成現金", AccountKind.CASH, 10_000),
            Account("bank", "合成銀行", AccountKind.BANK, 50_000), Account("card", "合成信用卡", AccountKind.CREDIT, 500)),
        categories = listOf(Category("food", "生活", "餐飲"), Category("travel", "交通", "車票", archived = true)),
        transactions = listOf(split("cash-split", "cash", 1_000, 700), split("bank-split", "bank", 500, 200),
            split("credit-split", "card", 1_500, 1_000)),
        favorites = listOf(Favorite("food-favorite", "合成午餐", fromAccountId = "cash", categoryId = "food")),
        quickNames = listOf("交通", "飲料")
    )

    private fun split(id: String, account: String, amount: Long, first: Long) = Transaction(
        id, "2026-10-14", TransactionType.EXPENSE, "合成拆分 $id", amount, fromAccountId = account,
        note = "原始備註", createdAt = stamp, updatedAt = "2026-10-14T02:04:05Z", source = mapOf("originalId" to id),
        splits = listOf(TransactionSplit("meal", "food", first, "午餐"), TransactionSplit("train", "travel", amount - first, "車票"))
    )

    private fun legacyFixture(version: Int) = fixture().let { source -> source.copy(
        schemaVersion = version, quickNames = listOf("吃", "飲料"),
        transactions = source.transactions.map { it.copy(categoryId = "food", splits = emptyList()) }
    ) }

    private fun legacyTransactionJson(transaction: Transaction) = JsonObject(
        LedgerJson.format.parseToJsonElement(LedgerJson.format.encodeToString(transaction)).jsonObject.filterKeys { it != "splits" }
    ).toString()

    private fun legacySnapshotJson(snapshot: LedgerSnapshot): String {
        val fields = LedgerJson.format.parseToJsonElement(LedgerJson.format.encodeToString(snapshot)).jsonObject.toMutableMap()
        fields.remove("trash")
        if (snapshot.schemaVersion < 3) fields.remove("planning")
        if (snapshot.schemaVersion == 1) fields.remove("quickNames")
        fields["transactions"] = JsonArray(fields.getValue("transactions").jsonArray.map { transaction ->
            JsonObject(transaction.jsonObject.filterKeys { it != "splits" })
        })
        return JsonObject(fields).toString()
    }

    private fun encryptedRoundTrip(snapshot: LedgerSnapshot) = encryptedJsonRoundTrip(LedgerJson.format.encodeToString(snapshot))

    private fun encryptedJsonRoundTrip(json: String): LedgerSnapshot {
        val password = "synthetic-trash-backup".toCharArray()
        val plain = json.toByteArray(Charsets.UTF_8)
        return try {
            val encrypted = BackupCrypto.encrypt(plain, password)
            val decoded = BackupCrypto.decrypt(encrypted, password)
            try { LedgerJson.format.decodeFromString(decoded.toString(Charsets.UTF_8)) }
            finally { decoded.fill(0) }
        } finally { plain.fill(0); password.fill('\u0000') }
    }

    private fun payloads(table: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        database.openHelper.readableDatabase.query("SELECT id, payload FROM $table").use { cursor ->
            while (cursor.moveToNext()) result[cursor.getString(0)] = cursor.getString(1)
        }
        return result
    }

    private fun revision(): Long = database.openHelper.readableDatabase.query("SELECT value FROM ledger_version WHERE id = 1").use {
        check(it.moveToFirst())
        it.getLong(0)
    }

    private fun forbidFinancialWrites() {
        for (table in listOf("accounts", "categories", "transactions", "favorites", "ledger_preferences", "ledger_planning")) {
            for (operation in listOf("INSERT", "UPDATE", "DELETE")) database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER forbid_${table}_$operation BEFORE $operation ON $table BEGIN SELECT RAISE(ABORT, 'financial rewrite'); END"
            )
        }
    }

    private fun openRepository() {
        repository = LedgerRepository::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(context)
        database = LedgerRepository::class.java.getDeclaredField("db").apply { isAccessible = true }.get(repository) as FinanceDatabase
    }

    private suspend inline fun <reified T : Throwable> expectFailure(crossinline block: suspend () -> Unit): T {
        val failure = try { block(); null } catch (error: Throwable) { error }
        assertTrue("Expected ${T::class.java.simpleName}, got $failure", failure is T)
        return failure as T
    }

    private class IsolatedContext(base: Context) : ContextWrapper(base) {
        private val prefix = "trash-instrumentation-${UUID.randomUUID()}-"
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
