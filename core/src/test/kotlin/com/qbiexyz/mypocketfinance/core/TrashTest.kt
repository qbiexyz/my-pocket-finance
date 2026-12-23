package com.qbiexyz.mypocketfinance.core

import com.qbiexyz.mypocketfinance.backup.BackupCrypto
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrashTest {
    private val now = Instant.parse("2026-10-15T01:02:03.123456789Z")
    private val base = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH, 100_000), Account("card", "信用卡", AccountKind.CREDIT, 1_000)),
        categories = listOf(Category("food", "生活", "餐飲"), Category("bus", "交通", "公車"))
    )
    private val tx = Transaction("original", "2026-10-01", TransactionType.EXPENSE, "完整交易", 500, "cash", note = "原始備註",
        createdAt = "2026-10-01T01:00:00Z", updatedAt = "2026-10-02T02:00:00Z", source = mapOf("sheetRow" to "123"),
        splits = listOf(TransactionSplit("meal", "food", 200, "午餐"), TransactionSplit("ride", "bus", 300, "返家")))

    @Test fun `delete removes financial effect while retaining complete original and restore returns exact fields`() {
        val source = base.copy(transactions = listOf(tx))
        val deleted = Trash.delete(source, tx.id, now)
        assertEquals(listOf(DeletedTransaction(tx, now.toString())), deleted.trash)
        assertEquals(emptyList(), deleted.transactions)
        assertEquals(base.accounts, deleted.accounts)
        assertEquals(base.planning, deleted.planning)
        assertEquals(Ledger.balances(base), Ledger.balances(deleted))
        assertEquals(MonthSummary(0, 0, emptyMap()), Ledger.monthSummary(deleted, "2026-10"))
        assertEquals(0, LedgerInsights.totals(deleted.transactions).count)
        assertEquals(BudgetProgress(0, 0, 1_000), Planning.budgetProgress(deleted, MonthlyBudget("all", "2026-10", limitMinor = 1_000)))
        val restored = Trash.restore(deleted, tx.id, now.plusSeconds(1))
        assertEquals(source, restored)
        assertEquals(Ledger.balances(source), Ledger.balances(restored))
        assertTrue(restored.trash.isEmpty())
    }

    @Test fun `restore works until immediately before exact thirty day expiry and rejects boundary`() {
        val deleted = Trash.delete(base.copy(transactions = listOf(tx)), tx.id, now)
        val deadline = now.plus(Duration.ofDays(30))
        assertEquals(deadline, Trash.expiresAt(deleted.trash.single()))
        assertEquals(listOf(tx), Trash.restore(deleted, tx.id, deadline.minusNanos(1)).transactions)
        listOf(deadline, deadline.plusNanos(1)).forEach { instant ->
            assertFailsWith<IllegalArgumentException> { Trash.restore(deleted, tx.id, instant) }
            assertTrue(Trash.pruneExpired(deleted, instant).trash.isEmpty())
        }
        assertEquals(deleted, Trash.pruneExpired(deleted, deadline.minusNanos(1)))
        assertEquals(deleted.accounts, Trash.pruneExpired(deleted, deadline).accounts)
        assertEquals(deleted.transactions, Trash.pruneExpired(deleted, deadline).transactions)
    }

    @Test fun `missing duplicate active and duplicate trash identifiers are rejected without modifying source`() {
        val source = base.copy(transactions = listOf(tx))
        val deleted = Trash.delete(source, tx.id, now)
        assertFailsWith<IllegalArgumentException> { Trash.delete(source, "missing", now) }
        assertFailsWith<IllegalArgumentException> { Trash.delete(deleted, tx.id, now) }
        assertFailsWith<IllegalArgumentException> { Trash.restore(source, tx.id, now) }
        assertFailsWith<IllegalArgumentException> { Trash.restore(deleted, "missing", now) }
        val conflict = deleted.copy(transactions = listOf(tx))
        assertTrue(Ledger.validate(conflict).any { "同時存在" in it })
        assertFailsWith<IllegalArgumentException> { Trash.restore(conflict, tx.id, now) }
        assertTrue(Ledger.validate(deleted.copy(trash = deleted.trash + deleted.trash)).any { "ID 重複" in it })
        assertEquals(listOf(tx), source.transactions)
        assertEquals(listOf(DeletedTransaction(tx, now.toString())), deleted.trash)
        val restored = Trash.restore(deleted, tx.id, now)
        assertFailsWith<IllegalArgumentException> { Trash.restore(restored, tx.id, now) }
    }

    @Test fun `trash validates historical structure and strict deletion timestamps without applying its balances`() {
        val valid = base.copy(trash = listOf(DeletedTransaction(tx, now.toString())))
        val invalidTimes = listOf("not-a-date", "2026-02-30T00:00:00Z", "2026-10-01", "2026-10-15T24:00:00Z", "2026-10-15T23:59:60Z")
        invalidTimes.forEach { timestamp ->
            val entry = valid.trash.single().copy(deletedAt = timestamp)
            assertTrue(Ledger.validate(valid.copy(trash = listOf(entry))).isNotEmpty(), timestamp)
            assertFailsWith<IllegalArgumentException> { Trash.expiresAt(entry) }
        }
        val invalidTransactions = listOf(tx.copy(date = "2026-02-30"), tx.copy(fromAccountId = "missing"), tx.copy(splits = tx.splits.take(1)), tx.copy(title = ""))
        invalidTransactions.forEach { transaction ->
            assertTrue(Ledger.validate(valid.copy(trash = listOf(DeletedTransaction(transaction, now.toString())))).isNotEmpty())
        }
        val hugeCredit = tx.copy(amountMinor = Long.MAX_VALUE, fromAccountId = "card", categoryId = "food", splits = emptyList())
        val harmlessTrash = base.copy(trash = listOf(DeletedTransaction(hugeCredit, now.toString())))
        assertEquals(emptyList(), Ledger.validate(harmlessTrash))
        assertEquals(1_000L, Ledger.balances(harmlessTrash).getValue("card"))
        assertFailsWith<IllegalArgumentException> { Trash.restore(harmlessTrash, hugeCredit.id, now) }
        assertEquals(listOf(hugeCredit), harmlessTrash.trash.map { it.transaction })
    }

    @Test fun `delete rejects newly unsafe remaining ledger and restore rejects month overflow atomically`() {
        val expense = tx.copy(amountMinor = 1, categoryId = "food", splits = emptyList())
        val income = Transaction("income", "2026-10-01", TransactionType.INCOME, "收入", 1, toAccountId = "cash")
        val source = base.copy(accounts = base.accounts.map { if (it.id == "cash") it.copy(openingMinor = Long.MAX_VALUE) else it }, transactions = listOf(expense, income))
        assertEquals(emptyList(), Ledger.validate(source))
        assertFailsWith<IllegalArgumentException> { Trash.delete(source, expense.id, now) }
        assertTrue(source.trash.isEmpty())
        assertEquals(2, source.transactions.size)
        val max = expense.copy(id = "max", amountMinor = Long.MAX_VALUE)
        val overflowMonth = base.copy(accounts = base.accounts.map { it.copy(openingMinor = 0) }, transactions = listOf(max), trash = listOf(DeletedTransaction(expense, now.toString())))
        assertEquals(emptyList(), Ledger.validate(overflowMonth))
        assertFailsWith<IllegalArgumentException> { Trash.restore(overflowMonth, expense.id, now) }
        assertEquals(listOf(max), overflowMonth.transactions)
        assertEquals(expense, overflowMonth.trash.single().transaction)
        assertFailsWith<IllegalArgumentException> { Trash.delete(base.copy(transactions = listOf(tx)), tx.id, Instant.MAX) }
    }

    @Test fun `recurring confirmation remains processed across delete restore and purge with no duplicate posting`() {
        val today = LocalDate.of(2026, 10, 15)
        val rule = RecurringRule("rent", "固定帳單", TransactionType.EXPENSE, 500, "cash", "food", "2026-10-01", RecurrenceFrequency.MONTHLY)
        val confirmed = Planning.confirm(base.copy(planning = PlanningData(rules = listOf(rule))), rule.id, "2026-10-01", 500, "2026-10-01", today)
        val id = confirmed.transactions.single().id
        val deleted = Trash.delete(confirmed, id, now)
        val restored = Trash.restore(deleted, id, now)
        val purged = Trash.pruneExpired(deleted, now.plus(Duration.ofDays(30)))
        listOf(deleted, restored, purged).forEach { snapshot ->
            assertEquals(confirmed.planning, snapshot.planning)
            assertTrue(Planning.pending(snapshot, today).isEmpty())
            assertFailsWith<IllegalArgumentException> { Planning.confirm(snapshot, rule.id, "2026-10-01", 500, "2026-10-01", today) }
        }
        assertEquals(confirmed.transactions, restored.transactions)
        assertTrue(purged.transactions.isEmpty())
        // Even a legacy/orphaned recurring row in trash cannot be confirmed a second time.
        val orphan = deleted.copy(planning = deleted.planning.copy(occurrences = emptyList()))
        assertFailsWith<IllegalArgumentException> { Planning.confirm(orphan, rule.id, "2026-10-01", 500, "2026-10-01", today) }
    }

    @Test fun `encrypted old backup retains original deadline and pruning never extends retention`() {
        val source = Trash.delete(base.copy(transactions = listOf(tx)), tx.id, now)
        val password = "synthetic-v030-trash".toCharArray()
        val ciphertext = BackupCrypto.encrypt(LedgerJson.format.encodeToString(source).toByteArray(), password)
        val restored = LedgerJson.format.decodeFromString<LedgerSnapshot>(BackupCrypto.decrypt(ciphertext, password).toString(Charsets.UTF_8))
        assertEquals(emptyList(), SnapshotChecks.compare(source, restored))
        assertEquals(source, restored)
        val later = now.plus(Duration.ofDays(31))
        assertTrue(Trash.pruneExpired(restored.currentFormat(), later).trash.isEmpty())
        assertFalse(source.trash.isEmpty())
        assertEquals(now.toString(), source.trash.single().deletedAt)
        assertFailsWith<IllegalArgumentException> { Trash.restore(restored, tx.id, later) }
    }

    @Test fun `readback checks trash transaction fields and deletion timestamp`() {
        val snapshot = Trash.delete(base.copy(transactions = listOf(tx)), tx.id, now)
        val changes = listOf(
            snapshot.copy(trash = emptyList()),
            snapshot.copy(trash = snapshot.trash.map { it.copy(deletedAt = now.plusSeconds(1).toString()) }),
            snapshot.copy(trash = snapshot.trash.map { it.copy(transaction = it.transaction.copy(note = "changed")) })
        )
        changes.forEach { assertTrue(SnapshotChecks.compare(snapshot, it).any { error -> "垃圾桶交易" in error }) }
    }
}
