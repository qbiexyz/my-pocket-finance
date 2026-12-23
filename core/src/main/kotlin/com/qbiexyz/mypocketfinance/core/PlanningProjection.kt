package com.qbiexyz.mypocketfinance.core

import java.math.BigInteger
import java.time.LocalDate
import java.time.YearMonth

data class BudgetBreakdown(val posted: BudgetProgress, val withScheduled: BudgetProgress, val possibleManualMinor: BigInteger)

data class FixedExpenses(
    val paidMinor: BigInteger, val pendingMinor: BigInteger, val possibleManualMinor: BigInteger
) {
    val totalMinor: BigInteger get() = paidMinor + pendingMinor + possibleManualMinor
}

/** Read-only views of an already loaded ledger. A manual match is never a confirmed occurrence. */
class PlanningProjection(private val snapshot: LedgerSnapshot) {
    private val rules = snapshot.planning.rules.filter { it.active }.sortedBy { it.id }
    private val processed = snapshot.planning.occurrences.mapTo(hashSetOf()) { it.ruleId to it.dueDate }
    private val manual by lazy {
        val handled = snapshot.planning.occurrences.mapNotNullTo(hashSetOf()) { it.transactionId }
        snapshot.transactions.asSequence().filter {
            it.id !in handled && (it.type == TransactionType.EXPENSE || it.type == TransactionType.INCOME)
        }.groupingBy(DuplicateTransactions::key).eachCount()
    }
    private val categories by lazy { snapshot.categories.associate { it.id to it.major } }

    /** Consume one possible match at a time, in stable rule order, before filtering by budget category. */
    internal fun pending(from: LocalDate?, through: LocalDate, accounts: Set<String>? = null,
                         expensesOnly: Boolean = false): Sequence<Pair<DueOccurrence, Boolean>> = sequence {
        val used = mutableMapOf<DuplicateTransactions.Key, Int>()
        for (rule in rules) {
            if (accounts != null && rule.accountId !in accounts) continue
            val expense = rule.type == TransactionType.EXPENSE
            if (expensesOnly && !expense) continue
            val start = from ?: LocalDate.parse(rule.startDate)
            for (day in Planning.scheduledDates(rule, start, through)) {
                val date = day.toString()
                if ((rule.id to date) in processed) continue
                val key = DuplicateTransactions.Key(date, rule.type, rule.amountMinor, rule.title.trim(),
                    rule.accountId.takeIf { expense }, rule.accountId.takeUnless { expense })
                val count = used[key] ?: 0
                val matched = count < (manual[key] ?: 0)
                if (matched) used[key] = count + 1
                yield(DueOccurrence(rule, date) to matched)
            }
        }
    }

    fun budget(budget: MonthlyBudget, today: LocalDate): BudgetBreakdown {
        val month = YearMonth.parse(budget.month)
        val all = Planning.calculateBudgetProgress(snapshot, budget)
        val posted = if (month.atEndOfMonth() <= today) all else
            Planning.calculateBudgetProgress(snapshot, budget, today.toString())
        val manual = pending(month.atDay(1), month.atEndOfMonth(), expensesOnly = true).filter { (item, matched) ->
            matched && (budget.major == null || categories[item.rule.categoryId] == budget.major)
        }.sumOf { it.first.rule.amountMinor.toBigInteger() }
        val pending = (all.plannedMinor.toBigInteger() - manual).toLongExactCompat()
        return BudgetBreakdown(posted.copy(plannedMinor = pending), all.copy(plannedMinor = pending), manual)
    }

    /** Group by due month, even if the linked payment was recorded on another day. */
    fun fixedExpenses(month: YearMonth, today: LocalDate): FixedExpenses {
        val linked = snapshot.planning.occurrences.asSequence()
            .filter { it.status == OccurrenceStatus.CONFIRMED && it.dueDate.startsWith("$month-") }
            .mapNotNull { it.transactionId }.toHashSet()
        var paid = BigInteger.ZERO
        var waiting = BigInteger.ZERO
        var manual = BigInteger.ZERO
        for (tx in snapshot.transactions) {
            if (tx.id !in linked || tx.type != TransactionType.EXPENSE) continue
            if (tx.date <= today.toString()) paid += tx.amountMinor.toBigInteger() else waiting += tx.amountMinor.toBigInteger()
        }
        for ((item, matched) in pending(month.atDay(1), month.atEndOfMonth(), expensesOnly = true)) {
            if (matched) manual += item.rule.amountMinor.toBigInteger() else waiting += item.rule.amountMinor.toBigInteger()
        }
        return FixedExpenses(paid, waiting, manual)
    }
}
