package com.qbiexyz.mypocketfinance.ai

import com.qbiexyz.mypocketfinance.core.*
import java.math.BigInteger
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/** Inclusive posting dates shared by the local review, AI context and default lookup interval. */
data class PostedWindow(val start: LocalDate, val end: LocalDate) {
    fun rows(snapshot: LedgerSnapshot): List<Transaction> {
        val range = start.toString()..end.toString()
        return snapshot.transactions.filter { it.date in range }
    }

    /** Match calendar months, clipping a partial final month to the same day when possible. */
    fun previous(): PostedWindow? {
        val months = ChronoUnit.MONTHS.between(YearMonth.from(start), YearMonth.from(end)) + 1
        val from = start.minusMonths(months)
        if (from.year < 1) return null
        val last = YearMonth.from(start).minusMonths(1)
        val through = if (end.dayOfMonth == end.lengthOfMonth()) last.atEndOfMonth()
            else last.atDay(minOf(end.dayOfMonth, last.lengthOfMonth()))
        return PostedWindow(from, through)
    }
}

fun MonthRange.postedWindow(today: LocalDate): PostedWindow? {
    val from = start.atDay(1)
    return if (from > today) null else PostedWindow(from, minOf(today, end.atEndOfMonth()))
}

data class CategorySpending(val major: String, val amount: BigInteger, val change: BigInteger?)
data class PeriodReview(
    val window: PostedWindow, val totals: TransactionTotals, val rows: List<Transaction>,
    val previous: PostedWindow?, val priorRows: List<Transaction>, val categories: List<CategorySpending>
)

fun FinanceReview.period(snapshot: LedgerSnapshot, range: MonthRange, today: LocalDate): PeriodReview? {
    val window = range.postedWindow(today) ?: return null
    val rows = window.rows(snapshot).sortedByDescending { it.date }
    val previous = window.previous()
    val priorRows = previous?.rows(snapshot).orEmpty().sortedByDescending { it.date }
    val names = snapshot.categories.associate { it.id to it.major }
    fun totalsByCategory(entries: List<Transaction>): Map<String, BigInteger> {
        val result = mutableMapOf<String, BigInteger>()
        for (tx in entries) {
            if (tx.type != TransactionType.EXPENSE && tx.type != TransactionType.REFUND) continue
            for (part in SplitTransactions.portions(tx)) {
                val major = names[part.categoryId] ?: continue
                val amount = part.amountMinor.toBigInteger()
                result[major] = (result[major] ?: BigInteger.ZERO) +
                    if (tx.type == TransactionType.REFUND) -amount else amount
            }
        }
        return result
    }
    val current = totalsByCategory(rows)
    val prior = totalsByCategory(priorRows)
    // A missing month is not evidence that the user spent nothing in that month.
    fun coversEachMonth(dates: PostedWindow, entries: List<Transaction>): Boolean {
        val months = ChronoUnit.MONTHS.between(YearMonth.from(dates.start), YearMonth.from(dates.end)) + 1
        return entries.asSequence().filter { it.type == TransactionType.EXPENSE || it.type == TransactionType.REFUND }
            .map { it.date.take(7) }.distinct().count().toLong() == months
    }
    val compare = previous != null && coversEachMonth(previous, priorRows) && coversEachMonth(window, rows)
    val keys = if (compare) current.keys + prior.keys else current.keys
    val categories = keys.map { name ->
        val total = current[name] ?: BigInteger.ZERO
        CategorySpending(name, total, if (compare) total - (prior[name] ?: BigInteger.ZERO) else null)
    }.sortedWith(compareByDescending<CategorySpending> { (it.change ?: it.amount).abs() }.thenBy { it.major })
    return PeriodReview(window, LedgerInsights.totals(rows), rows, previous.takeIf { compare },
        if (compare) priorRows else emptyList(), categories)
}

/** Preserve per-account movements for risk calculations. Collapse the two legs only for the preview. */
data class CashPreview(val date: LocalDate, val label: String, val amountMinor: Long?, val isSettlement: Boolean, val isTransfer: Boolean)
fun FinanceReview.preview(snapshot: LedgerSnapshot, days: List<AccountForecastDay>): List<CashPreview> {
    val accounts = snapshot.accounts.associate { it.id to it.name }
    // Only two-bank transfers have both a debit and a credit in this forecast.
    // A transfer to/from cash still carries a single signed bank movement.
    val accountsByTransaction = mutableMapOf<String, MutableList<String>>()
    for (day in days) for (item in day.items) {
        if (item.kind == ForecastKind.TRANSACTION) {
            accountsByTransaction.getOrPut(item.sourceId) { mutableListOf() }.add(day.accountId)
        }
    }
    val shown = mutableSetOf<String>()
    return buildList {
        for (day in days) for (item in day.items) {
            val pair = if (item.kind == ForecastKind.TRANSACTION) accountsByTransaction[item.sourceId] else null
            val amount = item.amountMinor
            if (pair?.size == 2 && amount != null) {
                if (!shown.add(item.sourceId)) continue
                val bank = accounts.getValue(day.accountId)
                val other = accounts.getValue(pair.first { it != day.accountId })
                val route = if (amount < 0L) "$bank → $other" else "$other → $bank"
                add(CashPreview(day.date, route, kotlin.math.abs(amount), false, true))
            } else {
                add(CashPreview(day.date, item.label, item.amountMinor, item.isSettlement, false))
            }
        }
    }
}
