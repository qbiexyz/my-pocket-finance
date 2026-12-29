package com.qbiexyz.mypocketfinance.core

import java.time.YearMonth

/** Inclusive whole months; presentation state only, never changes a stored ledger. */
data class MonthRange(val start: YearMonth, val end: YearMonth = start) {
    init {
        require(start.year in 1..9999 && end.year in 1..9999 && start <= end) { "起始月份不可晚於結束月份" }
    }
    fun contains(date: String): Boolean = date.take(7) in start.toString()..end.toString()
}

enum class TrendWindow(val label: String) {
    SIX_MONTHS("近六個月"), YEAR("近一年"), THIS_YEAR("今年"), CUSTOM("自訂");

    fun period(current: YearMonth, custom: MonthRange): MonthRange = when (this) {
        SIX_MONTHS -> MonthRange(current.minusMonths(5).coerceAtLeast(YearMonth.of(1, 1)), current)
        YEAR -> MonthRange(current.minusMonths(11).coerceAtLeast(YearMonth.of(1, 1)), current)
        THIS_YEAR -> MonthRange(YearMonth.of(current.year, 1), current)
        CUSTOM -> custom
    }
}

data class ExpenseSlice(val key: String, val label: String, val amountMinor: Long)

/** Validate the original ledger once. Never validate a filtered copy with missing linked rows. */
class OverviewIndex(snapshot: LedgerSnapshot, today: java.time.LocalDate) {
    init {
        val errors = Ledger.validate(snapshot)
        require(errors.isEmpty()) { errors.joinToString("\n") }
    }
    private val cutoff = today.toString()
    private val byMonth = snapshot.transactions.groupBy { it.date.take(7) }

    fun summary(range: MonthRange, includeFuture: Boolean = false): MonthSummary {
        val from = range.start.toString()
        val through = range.end.toString()
        val rows = if (from == through) byMonth[from].orEmpty()
            else byMonth.filterKeys { it in from..through }.values.flatten()
        return Ledger.summarize(if (includeFuture) rows else rows.filter { it.date <= cutoff })
    }
}

object OverviewReports {
    fun summary(snapshot: LedgerSnapshot, period: MonthRange): MonthSummary =
        Ledger.periodSummary(snapshot, period)

    /** Use the refund's posting period and allocated portions, even across purchase months. */
    fun refundsByCategory(snapshot: LedgerSnapshot, period: MonthRange): Map<String, Long> {
        val totals = mutableMapOf<String, Long>()
        snapshot.transactions.forEach { tx ->
            if (tx.type == TransactionType.REFUND && period.contains(tx.date)) {
                SplitTransactions.portions(tx).forEach { part ->
                    totals[part.categoryId] = Math.addExact(totals[part.categoryId] ?: 0L, part.amountMinor)
                }
            }
        }
        return totals
    }

    /** Only expense portions contribute, so card repayments and transfers are never counted twice. */
    fun slices(snapshot: LedgerSnapshot, summary: MonthSummary, major: String? = null): List<ExpenseSlice> {
        val categories = snapshot.categories.associateBy { it.id }
        val totals = linkedMapOf<String, ExpenseSlice>()
        summary.categoryTotals.forEach { (id, amount) ->
            val category = categories[id] ?: return@forEach
            if (major == null || category.major == major) {
                val key = if (major == null) category.major else id
                val label = if (major == null) category.major else category.minor
                totals[key] = ExpenseSlice(key, label, Math.addExact(totals[key]?.amountMinor ?: 0, amount))
            }
        }
        return totals.values.filter { it.amountMinor > 0 }.sortedWith(compareByDescending<ExpenseSlice> { it.amountMinor }.thenBy { it.key })
    }

    /** Includes zero months and groups records once, independent of the overview's selected range. */
    fun trend(snapshot: LedgerSnapshot, period: MonthRange): List<MonthlyCashFlow> {
        val grouped = snapshot.transactions.filter {
            period.contains(it.date) && it.type in listOf(TransactionType.INCOME, TransactionType.EXPENSE, TransactionType.REFUND)
        }.groupBy { it.date.take(7) }
        return generateSequence(period.start) { if (it < period.end) it.plusMonths(1) else null }.map { month ->
            val total = LedgerInsights.totals(grouped[month.toString()].orEmpty())
            MonthlyCashFlow(month.toString(), total.incomeMinor, total.expenseMinor, total.netMinor)
        }.toList()
    }
}
