package com.qbiexyz.mypocketfinance.core

import com.qbiexyz.mypocketfinance.backup.BackupCrypto
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PlanningTest {
    private val today = LocalDate.of(2026, 10, 14)
    private val base = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH, 100_000), Account("bank", "銀行", AccountKind.BANK, 900_000), Account("card", "信用卡", AccountKind.CREDIT, 10_000)),
        categories = listOf(Category("food", "生活", "餐飲"), Category("travel", "交通", "捷運"))
    )
    private fun rule(id: String = "rent", start: String = "2026-10-01", frequency: RecurrenceFrequency = RecurrenceFrequency.MONTHLY) =
        RecurringRule(id, "固定支出", TransactionType.EXPENSE, 10_000, "bank", "food", start, frequency)
    private fun withRules(vararg rules: RecurringRule) = base.copy(planning = PlanningData(rules = rules.toList()))
    private fun expense(id: String, amount: Long, date: String = "2026-10-10", account: String = "cash", category: String = "food") =
        Transaction(id, date, TransactionType.EXPENSE, "支出", amount, fromAccountId = account, categoryId = category)

    @Test fun `month ends and leap days always derive from original anchor`() {
        val monthly = withRules(rule(start = "2024-01-31"))
        assertEquals(listOf("2024-01-31", "2024-02-29", "2024-03-31", "2024-04-30"), Planning.pending(monthly, LocalDate.of(2024, 4, 30)).map { it.dueDate })
        val annual = withRules(rule(start = "2024-02-29", frequency = RecurrenceFrequency.YEARLY))
        assertEquals(listOf("2024-02-29", "2025-02-28", "2026-02-28", "2027-02-28", "2028-02-29"), Planning.pending(annual, LocalDate.of(2028, 3, 1)).map { it.dueDate })
        assertTrue(Planning.pending(monthly, LocalDate.of(2024, 1, 30)).isEmpty())
    }

    @Test fun `limited pending results remain oldest first and never discard backlog`() {
        val snapshot = withRules(rule("b", "2026-08-03", RecurrenceFrequency.WEEKLY), rule("a", "2026-08-01"), rule("paused", "2020-01-01").copy(active = false))
        val first = Planning.pending(snapshot, today, limit = 3)
        assertEquals(listOf("2026-08-01", "2026-08-03", "2026-08-10"), first.map { it.dueDate })
        assertEquals(first, Planning.pending(snapshot, today, limit = 3))
        val skipped = Planning.skip(snapshot, first[0].rule.id, first[0].dueDate, today)
        assertEquals(listOf("2026-08-03", "2026-08-10", "2026-08-17"), Planning.pending(skipped, today, limit = 3).map { it.dueDate })
        assertTrue(Planning.pending(snapshot, today, limit = 200).size > 3)
        assertTrue(Planning.pending(snapshot, today, from = today.plusDays(1)).isEmpty())
        assertFailsWith<IllegalArgumentException> { Planning.pending(snapshot, today, limit = -1) }
    }

    @Test fun `far past start jumps directly to requested period and last supported day works`() {
        val snapshot = withRules(rule("weekly", "0001-01-01", RecurrenceFrequency.WEEKLY), rule("monthly", "0001-01-31"), rule("yearly", "0004-02-29", RecurrenceFrequency.YEARLY))
        val dates = Planning.pending(snapshot, LocalDate.of(9999, 12, 31), LocalDate.of(9999, 12, 1), 200)
        assertTrue(dates.isNotEmpty())
        assertTrue(dates.all { it.dueDate.startsWith("9999-12-") })
        assertEquals("9999-12-31", dates.last().dueDate)
        assertEquals("0001-01-01", Planning.pending(snapshot, today, limit = 1).single().dueDate)
    }

    @Test fun `confirmation atomically creates one transaction with chosen amount and date`() {
        val original = withRules(rule())
        val confirmed = Planning.confirm(original, "rent", "2026-10-01", 12_345, "2026-10-03", today)
        assertEquals(original.accounts, confirmed.accounts)
        assertEquals(original.categories, confirmed.categories)
        assertEquals(1, confirmed.transactions.size)
        val tx = confirmed.transactions.single()
        assertEquals(12_345L, tx.amountMinor)
        assertEquals("2026-10-03", tx.date)
        assertEquals(TransactionType.EXPENSE, tx.type)
        assertEquals("bank", tx.fromAccountId)
        assertEquals("food", tx.categoryId)
        assertEquals(OccurrenceStatus.CONFIRMED, confirmed.planning.occurrences.single().status)
        assertEquals(tx.id, confirmed.planning.occurrences.single().transactionId)
        assertEquals(887_655L, Ledger.balances(confirmed).getValue("bank"))
        assertTrue(Planning.pending(confirmed, today).isEmpty())
        assertEquals(emptyList(), Ledger.validate(confirmed))
        assertTrue(original.transactions.isEmpty())
        assertTrue(original.planning.occurrences.isEmpty())
    }

    @Test fun `processed occurrences stay processed even when underlying transaction is deleted or edited`() {
        val confirmed = Planning.confirm(withRules(rule()), "rent", "2026-10-01", 10_000, "2026-10-01", today)
        val deleted = confirmed.copy(transactions = emptyList())
        val edited = confirmed.copy(transactions = confirmed.transactions.map { it.copy(amountMinor = 5_000, date = "2026-09-30") })
        listOf(confirmed, deleted, edited).forEach {
            assertEquals(emptyList(), Ledger.validate(it))
            assertTrue(Planning.pending(it, today).isEmpty())
            assertFailsWith<IllegalArgumentException> { Planning.confirm(it, "rent", "2026-10-01", 1, "2026-10-01", today) }
            assertFailsWith<IllegalArgumentException> { Planning.skip(it, "rent", "2026-10-01", today) }
        }
        val skipped = Planning.skip(withRules(rule()), "rent", "2026-10-01", today)
        assertEquals(base.transactions, skipped.transactions)
        assertEquals(Ledger.balances(base), Ledger.balances(skipped))
        assertFailsWith<IllegalArgumentException> { Planning.confirm(skipped, "rent", "2026-10-01", 1, "2026-10-01", today) }
    }

    @Test fun `occurrence and transaction IDs are deterministic and preexisting transaction prevents duplicate`() {
        val snapshot = withRules(rule())
        val first = Planning.confirm(snapshot, "rent", "2026-10-01", 1, "2026-10-01", today)
        val repeated = Planning.confirm(snapshot, "rent", "2026-10-01", 2, "2026-10-02", today)
        assertEquals(first.planning.occurrences, repeated.planning.occurrences)
        assertEquals(first.transactions.single().id, repeated.transactions.single().id)
        val orphan = snapshot.copy(transactions = first.transactions)
        assertFailsWith<IllegalArgumentException> { Planning.confirm(orphan, "rent", "2026-10-01", 1, "2026-10-01", today) }
    }

    @Test fun `future malformed unscheduled inactive and archived confirmation cannot alter money`() {
        val snapshot = withRules(rule())
        listOf("2026-10-02", "2026-11-01", "2026-02-30", "2026-9-01").forEach { due ->
            assertFailsWith<IllegalArgumentException>(due) { Planning.confirm(snapshot, "rent", due, 1, "2026-10-01", today) }
            assertFailsWith<IllegalArgumentException>(due) { Planning.skip(snapshot, "rent", due, today) }
        }
        listOf("2026-10-15", "2026-02-30", "0000-01-01").forEach { date ->
            assertFailsWith<IllegalArgumentException> { Planning.confirm(snapshot, "rent", "2026-10-01", 1, date, today) }
        }
        assertFailsWith<IllegalArgumentException> { Planning.confirm(snapshot, "rent", "2026-10-01", 0, "2026-10-01", today) }
        assertFailsWith<IllegalArgumentException> { Planning.skip(withRules(rule().copy(active = false)), "rent", "2026-10-01", today) }
        val archivedAccount = snapshot.copy(accounts = snapshot.accounts.map { it.copy(archived = true) })
        val archivedCategory = snapshot.copy(categories = snapshot.categories.map { it.copy(archived = true) })
        listOf(archivedAccount, archivedCategory).forEach {
            assertEquals(emptyList(), Ledger.validate(it))
            assertFailsWith<IllegalArgumentException> { Planning.confirm(it, "rent", "2026-10-01", 1, "2026-10-01", today) }
            assertFalse(Planning.saveRule(it, rule().copy(active = false)).planning.rules.single().active)
            assertTrue(Planning.skip(it, "rent", "2026-10-01", today).transactions.isEmpty())
        }
    }

    @Test fun `income confirmations choose receiving account and rule validation rejects other types`() {
        val income = rule().copy(type = TransactionType.INCOME, categoryId = null)
        val confirmed = Planning.confirm(withRules(income), income.id, "2026-10-01", 7_500, "2026-10-01", today)
        assertEquals("bank", confirmed.transactions.single().toAccountId)
        assertEquals(null, confirmed.transactions.single().fromAccountId)
        assertEquals(907_500L, Ledger.balances(confirmed).getValue("bank"))
        listOf(income.copy(accountId = "card"), rule().copy(type = TransactionType.TRANSFER), rule().copy(type = TransactionType.REPAYMENT), rule().copy(categoryId = null)).forEach {
            assertFailsWith<IllegalArgumentException> { Planning.saveRule(base, it) }
        }
    }

    @Test fun `processed schedule cannot change or disappear but title amount and pause can change`() {
        val snapshot = Planning.skip(withRules(rule()), "rent", "2026-10-01", today)
        listOf(rule(start = "2026-09-01"), rule(frequency = RecurrenceFrequency.WEEKLY)).forEach {
            assertFailsWith<IllegalArgumentException> { Planning.saveRule(snapshot, it) }
        }
        val updated = Planning.saveRule(snapshot, rule().copy(title = "調整名稱", amountMinor = 20_000, active = false))
        assertEquals(snapshot.planning.occurrences, updated.planning.occurrences)
        assertTrue(Ledger.validate(snapshot.copy(planning = snapshot.planning.copy(rules = emptyList()))).any { "規則不存在" in it })
    }

    @Test fun `budgets isolate transaction month and current major exclude transfers and card repayments`() {
        val snapshot = withRules(rule("future", "2026-10-31"), rule("travel", "2026-10-20").copy(categoryId = "travel"), rule("inactive").copy(active = false)).copy(transactions = listOf(
            expense("cash-food", 3_000), expense("card-food", 2_000, account = "card"), expense("travel", 1_000, category = "travel"),
            expense("last-month", 8_000, "2026-09-30"),
            Transaction("transfer", "2026-10-10", TransactionType.TRANSFER, "轉帳", 9_000, "bank", "cash"),
            Transaction("repay", "2026-10-10", TransactionType.REPAYMENT, "繳卡費", 9_000, "bank", "card")
        ))
        val overall = MonthlyBudget("all", "2026-10", limitMinor = 50_000)
        val food = MonthlyBudget("food", "2026-10", "生活", 20_000)
        assertEquals(BudgetProgress(6_000, 20_000, 44_000), Planning.budgetProgress(snapshot, overall))
        assertEquals(BudgetProgress(5_000, 10_000, 15_000), Planning.budgetProgress(snapshot, food))
        assertEquals(BudgetProgress(0, 20_000, 50_000), Planning.budgetProgress(snapshot, overall.copy(month = "2026-11")))
        val regrouped = snapshot.copy(categories = snapshot.categories.map { it.copy(major = "其他") })
        assertEquals(BudgetProgress(0, 0, 20_000), Planning.budgetProgress(regrouped, food))
        assertEquals(BudgetProgress(6_000, 20_000, -5_999), Planning.budgetProgress(snapshot, overall.copy(limitMinor = 1)))
    }

    @Test fun `planned budget includes every unresolved occurrence beyond display limit`() {
        val rules = (1..100).map { rule("r$it", "2026-10-01", RecurrenceFrequency.WEEKLY).copy(amountMinor = 100) }
        val snapshot = base.copy(planning = PlanningData(rules = rules))
        val budget = MonthlyBudget("all", "2026-10", limitMinor = 100_000)
        assertEquals(200, Planning.pending(snapshot, LocalDate.of(2026, 10, 31)).size)
        assertEquals(BudgetProgress(0, 50_000, 100_000), Planning.budgetProgress(snapshot, budget))
        val skipped = Planning.skip(snapshot, "r1", "2026-10-01", today)
        val confirmed = Planning.confirm(skipped, "r2", "2026-10-01", 250, "2026-10-02", today)
        assertEquals(BudgetProgress(250, 49_800, 99_750), Planning.budgetProgress(confirmed, budget))
    }

    @Test fun `budget uniqueness and month checks do not require major foreign key`() {
        val budget = MonthlyBudget("all", "2026-10", limitMinor = 10_000)
        val saved = Planning.saveBudget(base, budget)
        assertEquals(20_000L, Planning.saveBudget(saved, budget.copy(limitMinor = 20_000)).planning.budgets.single().limitMinor)
        assertFailsWith<IllegalArgumentException> { Planning.saveBudget(saved, budget.copy(id = "duplicate")) }
        listOf(budget.copy(month = "2026-13"), budget.copy(month = "2026-1"), budget.copy(major = " "), budget.copy(limitMinor = 0)).forEach {
            assertFailsWith<IllegalArgumentException> { Planning.saveBudget(base, it) }
        }
        assertEquals("未使用分類", Planning.saveBudget(base, budget.copy(major = "未使用分類")).planning.budgets.single().major)
    }

    @Test fun `allocation is virtual shared across goals and metadata cannot bypass allocation`() {
        val first = SavingsGoal("one", "備用金", 500_000)
        val second = SavingsGoal("two", "旅遊", 800_000)
        val snapshot = Planning.saveGoal(Planning.saveGoal(base, first), second)
        val allocated = Planning.allocate(snapshot, "one", 600_000)
        assertEquals(400_000L, Planning.availableToAllocate(allocated))
        assertEquals(Ledger.balances(snapshot), Ledger.balances(allocated))
        assertEquals(snapshot.transactions, allocated.transactions)
        assertEquals(snapshot.accounts, allocated.accounts)
        assertFailsWith<IllegalArgumentException> { Planning.allocate(allocated, "two", 400_001) }
        val full = Planning.allocate(allocated, "two", 400_000)
        assertEquals(0L, Planning.availableToAllocate(full))
        assertEquals(50_000L, Planning.availableToAllocate(Planning.allocate(full, "one", -50_000)))
        assertFailsWith<IllegalArgumentException> { Planning.allocate(full, "two", -400_001) }
        assertFailsWith<IllegalArgumentException> { Planning.saveGoal(full, first.copy(allocatedMinor = 1)) }
        assertFailsWith<IllegalArgumentException> { Planning.saveGoal(base, first.copy(allocatedMinor = 1)) }
        val renamed = Planning.saveGoal(full, full.planning.goals.first().copy(name = "新名稱", targetMinor = 900_000))
        assertEquals(600_000L, renamed.planning.goals.first().allocatedMinor)
        val deleted = full.copy(planning = full.planning.copy(goals = full.planning.goals.filterNot { it.id == "one" }))
        assertEquals(600_000L, Planning.availableToAllocate(deleted))
    }

    @Test fun `later spending can create a shortfall without invalidating old allocations and returns remain possible`() {
        val allocated = Planning.allocate(Planning.saveGoal(base, SavingsGoal("one", "備用金", 1_000_000)), "one", 1_000_000)
        val spent = allocated.copy(transactions = listOf(expense("spent", 80_000)))
        assertEquals(emptyList(), Ledger.validate(spent))
        assertEquals(-80_000L, Planning.availableToAllocate(spent))
        assertFailsWith<IllegalArgumentException> { Planning.allocate(spent, "one", 1) }
        assertEquals(-30_000L, Planning.availableToAllocate(Planning.allocate(spent, "one", -50_000)))
        val negativeAssets = spent.copy(transactions = listOf(expense("spent", 2_000_000, account = "bank")))
        assertEquals(-1_000_000L, Planning.availableToAllocate(negativeAssets))
        assertEquals(0L, Planning.availableToAllocate(Planning.allocate(negativeAssets, "one", -1_000_000)))
    }

    @Test fun `suggested monthly is an exact ceiling with inclusive target month`() {
        val goal = SavingsGoal("one", "目標", 101, "2026-12-31")
        assertEquals(34L, Planning.suggestedMonthly(goal, today))
        assertEquals(101L, Planning.suggestedMonthly(goal.copy(targetDate = null), today))
        assertEquals(101L, Planning.suggestedMonthly(goal.copy(targetDate = "2026-09-30"), today))
        assertEquals(0L, Planning.suggestedMonthly(goal.copy(allocatedMinor = 200), today))
        assertEquals(Long.MAX_VALUE / 2 + 1, Planning.suggestedMonthly(goal.copy(targetMinor = Long.MAX_VALUE, targetDate = "2026-11-01"), today))
        assertEquals(Long.MAX_VALUE, Planning.suggestedMonthly(goal.copy(targetMinor = Long.MAX_VALUE, targetDate = null), today))
    }

    @Test fun `overflow is rejected rather than wrapping financial or planned totals`() {
        val enormous = withRules(rule("huge", "2026-10-01", RecurrenceFrequency.WEEKLY).copy(amountMinor = Long.MAX_VALUE))
        val budget = MonthlyBudget("all", "2026-10", limitMinor = 1)
        assertFailsWith<IllegalArgumentException> { Planning.budgetProgress(enormous, budget) }
        assertFailsWith<IllegalArgumentException> { Planning.saveBudget(enormous, budget) }
        val overflowGoals = base.copy(planning = PlanningData(goals = listOf(SavingsGoal("a", "a", 1, allocatedMinor = Long.MAX_VALUE), SavingsGoal("b", "b", 1, allocatedMinor = 1))))
        assertTrue(Ledger.validate(overflowGoals).any { "範圍" in it })
        val allocated = base.copy(planning = PlanningData(goals = listOf(SavingsGoal("a", "a", 1, allocatedMinor = Long.MAX_VALUE))))
        assertFailsWith<IllegalArgumentException> { Planning.allocate(allocated, "a", 1) }
        val almostFull = withRules(rule().copy(type = TransactionType.INCOME, categoryId = null)).copy(accounts = base.accounts.map { if (it.id == "bank") it.copy(openingMinor = Long.MAX_VALUE) else it })
        assertFailsWith<IllegalArgumentException> { Planning.confirm(almostFull, "rent", "2026-10-01", 1, "2026-10-01", today) }
        assertTrue(almostFull.planning.occurrences.isEmpty())
    }

    @Test fun `fingerprints are deterministic and only relevant baseline changes make checks stale`() {
        val transactions = listOf(expense("one", 1).copy(source = mapOf("z" to "1", "a" to "2")), expense("two", 2), expense("other", 3, account = "bank"))
        val snapshot = base.copy(transactions = transactions)
        val fingerprint = Planning.fingerprint(snapshot, "cash")
        assertEquals(fingerprint, Planning.fingerprint(snapshot.copy(exportedAt = "changed", transactions = transactions.reversed().map { it.copy(source = it.source.toSortedMap()) }), "cash"))
        assertEquals(fingerprint, Planning.fingerprint(snapshot.copy(transactions = transactions.filterNot { it.id == "other" }), "cash"))
        assertNotEquals(fingerprint, Planning.fingerprint(snapshot.copy(transactions = transactions.filterNot { it.id == "one" }), "cash"))
        assertNotEquals(fingerprint, Planning.fingerprint(snapshot.copy(transactions = transactions.map { if (it.id == "one") it.copy(amountMinor = 5) else it }), "cash"))
        assertNotEquals(fingerprint, Planning.fingerprint(snapshot.copy(accounts = snapshot.accounts.map { if (it.id == "cash") it.copy(openingMinor = 0) else it }), "cash"))
        assertNotEquals(fingerprint, Planning.fingerprint(snapshot.copy(accounts = snapshot.accounts.map { if (it.id == "cash") it.copy(kind = AccountKind.BANK) else it }), "cash"))
    }

    @Test fun `reconciliation preserves all financial records and rejects stale baseline`() {
        val snapshot = base.copy(transactions = listOf(Transaction("repay", "2026-10-10", TransactionType.REPAYMENT, "繳卡費", 20_000, "bank", "card")))
        val fingerprint = Planning.fingerprint(snapshot, "card")
        val checked = Planning.reconcile(snapshot, "card", -5_000, fingerprint)
        val record = checked.planning.reconciliations.single()
        assertEquals(-10_000L, record.ledgerBalanceMinor)
        assertEquals(-5_000L, record.actualBalanceMinor)
        assertEquals(snapshot.transactions, checked.transactions)
        assertEquals(snapshot.accounts, checked.accounts)
        assertEquals(Ledger.balances(snapshot), Ledger.balances(checked))
        assertTrue(Planning.isCurrent(checked, record))
        val changed = checked.copy(transactions = emptyList())
        assertFalse(Planning.isCurrent(changed, record))
        assertFailsWith<IllegalArgumentException> { Planning.reconcile(changed, "card", 0, fingerprint) }
        assertEquals(Long.MIN_VALUE, Planning.reconcile(snapshot, "card", Long.MIN_VALUE, fingerprint).planning.reconciliations.single().actualBalanceMinor)
    }

    @Test fun `schema upgrades and encrypted serialization preserve all planning and original finance`() {
        val snapshot = fullSnapshot()
        val password = "synthetic-backup-password".toCharArray()
        val encrypted = BackupCrypto.encrypt(LedgerJson.format.encodeToString(snapshot).toByteArray(), password)
        val restored = LedgerJson.format.decodeFromString<LedgerSnapshot>(BackupCrypto.decrypt(encrypted, password).toString(Charsets.UTF_8))
        assertEquals(emptyList(), SnapshotChecks.compare(snapshot, restored))
        assertEquals(snapshot.planning, restored.planning)
        listOf(1, 2).forEach { version ->
            val legacy = base.copy(schemaVersion = version, transactions = listOf(expense("old", 1)))
            val upgraded = legacy.currentFormat()
            assertEquals(CURRENT_LEDGER_VERSION, upgraded.schemaVersion)
            assertEquals(legacy.accounts, upgraded.accounts)
            assertEquals(legacy.transactions, upgraded.transactions)
            assertEquals(PlanningData(), upgraded.planning)
            assertEquals(emptyList(), SnapshotChecks.compare(legacy, upgraded))
            val corrupt = snapshot.copy(schemaVersion = version)
            assertTrue(Ledger.validate(corrupt).any { "舊版帳本" in it })
            assertFailsWith<IllegalArgumentException> { corrupt.currentFormat() }
        }
        val rawLegacy = """{"schemaVersion":2,"accounts":[],"categories":[],"transactions":[],"favorites":[]}"""
        assertEquals(PlanningData(), LedgerJson.format.decodeFromString<LedgerSnapshot>(rawLegacy).planning)
    }

    @Test fun `corrupt planning backups are rejected for references states dates IDs and amounts`() {
        val snapshot = fullSnapshot()
        val data = snapshot.planning
        val record = data.occurrences.single()
        val variants = listOf(
            data.copy(rules = data.rules + data.rules.first()),
            data.copy(rules = data.rules.map { it.copy(id = "") }),
            data.copy(rules = data.rules.map { it.copy(accountId = "missing") }),
            data.copy(rules = data.rules.map { it.copy(startDate = "2026-02-30") }),
            data.copy(rules = data.rules.map { it.copy(amountMinor = 0) }),
            data.copy(occurrences = listOf(record.copy(id = "fabricated"))),
            data.copy(occurrences = listOf(record.copy(ruleId = "missing"))),
            data.copy(occurrences = listOf(record.copy(transactionId = "other"))),
            data.copy(occurrences = listOf(record.copy(dueDate = "2026-10-02"))),
            data.copy(occurrences = listOf(record.copy(status = OccurrenceStatus.SKIPPED))),
            data.copy(occurrences = listOf(record, record)),
            data.copy(goals = data.goals.map { it.copy(allocatedMinor = -1) }),
            data.copy(goals = data.goals.map { it.copy(targetMinor = 0) }),
            data.copy(goals = data.goals.map { it.copy(targetDate = "2026-02-30") }),
            data.copy(reconciliations = data.reconciliations.map { it.copy(accountId = "missing") }),
            data.copy(reconciliations = data.reconciliations.map { it.copy(checkedAt = "not an instant") }),
            data.copy(reconciliations = data.reconciliations.map { it.copy(fingerprint = "invalid") })
        )
        variants.forEach { variant ->
            val encoded = LedgerJson.format.encodeToString(snapshot.copy(planning = variant))
            assertTrue(Ledger.validate(LedgerJson.format.decodeFromString<LedgerSnapshot>(encoded)).isNotEmpty(), encoded)
        }
        val unknownEnum = LedgerJson.format.encodeToString(snapshot).replace("\"CONFIRMED\"", "\"UNKNOWN\"")
        assertFailsWith<SerializationException> { LedgerJson.format.decodeFromString<LedgerSnapshot>(unknownEnum) }
    }

    @Test fun `read back comparison checks every planning collection and field`() {
        val snapshot = fullSnapshot()
        val data = snapshot.planning
        val changed = listOf(
            data.copy(rules = data.rules.map { it.copy(title = "changed") }),
            data.copy(occurrences = emptyList()),
            data.copy(budgets = data.budgets.map { it.copy(limitMinor = 100) }),
            data.copy(goals = data.goals.map { it.copy(name = "changed") }),
            data.copy(reconciliations = data.reconciliations.map { it.copy(actualBalanceMinor = 1) })
        )
        changed.forEach { assertTrue(SnapshotChecks.compare(snapshot, snapshot.copy(planning = it)).isNotEmpty()) }
        assertEquals(emptyList(), SnapshotChecks.compare(snapshot, snapshot.copy(exportedAt = "other")))
    }

    private fun fullSnapshot(): LedgerSnapshot {
        var snapshot = Planning.confirm(withRules(rule()), "rent", "2026-10-01", 1_000, "2026-10-01", today)
        snapshot = Planning.saveBudget(snapshot, MonthlyBudget("all", "2026-10", limitMinor = 50_000))
        snapshot = Planning.saveGoal(snapshot, SavingsGoal("goal", "備用金", 50_000, "2027-03-31"))
        snapshot = Planning.allocate(snapshot, "goal", 20_000)
        return Planning.reconcile(snapshot, "bank", 899_000, Planning.fingerprint(snapshot, "bank"))
    }
}
