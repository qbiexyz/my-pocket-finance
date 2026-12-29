package com.qbiexyz.mypocketfinance.core

import java.math.BigInteger
import java.time.LocalDate
import java.time.YearMonth
import java.util.PriorityQueue

data class BudgetBreakdown(val posted: BudgetProgress, val withScheduled: BudgetProgress, val possibleManualMinor: BigInteger)

data class FixedExpenses(
    val paidMinor: BigInteger, val pendingMinor: BigInteger, val possibleManualMinor: BigInteger
) {
    val totalMinor: BigInteger get() = paidMinor + pendingMinor + possibleManualMinor
}

/** Read-only views of an already loaded ledger. Only the user can link a manual payment. */
class PlanningProjection(private val snapshot: LedgerSnapshot) {
    private val rules = snapshot.planning.rules.filter { it.active }.sortedBy { it.id }
    private val processed = snapshot.planning.occurrences.mapTo(hashSetOf()) { it.ruleId to it.dueDate }
    /** Keep the refund cutoff with each exact match so future refunds cannot erase today's payment. */
    private val manual by lazy {
        val handled = snapshot.planning.occurrences.mapNotNullTo(hashSetOf()) { it.transactionId }
        val refunds = snapshot.transactions.asSequence().filter { it.refundedTransactionId != null }
            .groupBy { it.refundedTransactionId }
        snapshot.transactions.asSequence().filter {
            it.id !in handled && (it.type == TransactionType.EXPENSE || it.type == TransactionType.INCOME)
        }.groupBy(DuplicateTransactions::key) { tx ->
            refunds[tx.id]?.takeIf { rows -> rows.sumOf { it.amountMinor } == tx.amountMinor }?.maxOf { it.date }
        }
    }
    private val categories by lazy { snapshot.categories.associate { it.id to it.major } }

    /** The repository validates writes. UI reads reuse these indexes without validating every transaction. */
    fun due(through: LocalDate, from: LocalDate? = null, limit: Int = 200): List<DueOccurrence> {
        require(limit >= 0) { "顯示筆數不可小於零" }
        Planning.requireDateRange(through)
        from?.let(Planning::requireDateRange)
        if (limit == 0 || (from != null && from > through)) return emptyList()
        data class Cursor(val rule: RecurringRule, val dates: Iterator<LocalDate>, val date: LocalDate)
        val queue = PriorityQueue(compareBy<Cursor> { it.date }.thenBy { it.rule.id })
        fun advance(rule: RecurringRule, dates: Iterator<LocalDate>) {
            while (dates.hasNext()) {
                val date = dates.next()
                if ((rule.id to date.toString()) !in processed) {
                    queue.add(Cursor(rule, dates, date))
                    return
                }
            }
        }
        rules.forEach { rule ->
            advance(rule, Planning.scheduledDates(rule, from ?: LocalDate.parse(rule.startDate), through).iterator())
        }
        val result = mutableListOf<DueOccurrence>()
        while (queue.isNotEmpty() && result.size < limit) {
            val cursor = queue.remove()
            result += DueOccurrence(cursor.rule, cursor.date.toString())
            advance(cursor.rule, cursor.dates)
        }
        return result
    }

    fun nextOccurrences(): Map<String, String> = rules.mapNotNull { rule ->
        Planning.scheduledDates(rule, LocalDate.parse(rule.startDate), Planning.lastDate)
            .firstOrNull { (rule.id to it.toString()) !in processed }
            ?.let { rule.id to it.toString() }
    }.toMap()

    /** Consume one possible match at a time, in stable rule order, before filtering by budget category. */
    internal fun pending(from: LocalDate?, through: LocalDate, accounts: Set<String>? = null,
                         expensesOnly: Boolean = false, asOf: LocalDate = through): Sequence<Pair<DueOccurrence, Boolean>> = sequence {
        val used = mutableMapOf<DuplicateTransactions.Key, Int>()
        val cutoff = asOf.toString()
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
                val matched = count < manual[key].orEmpty().count { it == null || it > cutoff }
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
        val manual = pending(month.atDay(1), month.atEndOfMonth(), expensesOnly = true, asOf = today).filter { (item, matched) ->
            matched && (budget.major == null || categories[item.rule.categoryId] == budget.major)
        }.sumOf { it.first.rule.amountMinor.toBigInteger() }
        val pending = (all.plannedMinor.toBigInteger() - manual).toLongExactCompat()
        return BudgetBreakdown(posted.copy(plannedMinor = pending), all.copy(plannedMinor = pending), manual)
    }

    /** Attribute posted refunds to the original due month. Budgets still follow posting dates. */
    fun fixedExpenses(month: YearMonth, today: LocalDate): FixedExpenses {
        val linked = snapshot.planning.occurrences.asSequence()
            .filter { it.dueDate.startsWith("$month-") && it.link?.type != TransactionType.INCOME }
            .mapNotNull { it.transactionId }.toHashSet()
        val through = today.toString()
        var paid = BigInteger.ZERO
        var waiting = BigInteger.ZERO
        var manual = BigInteger.ZERO
        for (tx in snapshot.transactions) {
            if (tx.type == TransactionType.EXPENSE && tx.id in linked) {
                if (tx.date <= through) paid += tx.amountMinor.toBigInteger() else waiting += tx.amountMinor.toBigInteger()
            } else if (tx.refundedTransactionId in linked && tx.date <= through) {
                paid -= tx.amountMinor.toBigInteger()
            }
        }
        for ((item, matched) in pending(month.atDay(1), month.atEndOfMonth(), expensesOnly = true, asOf = today)) {
            if (matched) manual += item.rule.amountMinor.toBigInteger() else waiting += item.rule.amountMinor.toBigInteger()
        }
        return FixedExpenses(paid, waiting, manual)
    }
}
