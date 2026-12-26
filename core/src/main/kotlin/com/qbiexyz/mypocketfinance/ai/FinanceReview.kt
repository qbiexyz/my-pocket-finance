package com.qbiexyz.mypocketfinance.ai

import com.qbiexyz.mypocketfinance.core.*
import java.math.BigInteger
import java.time.LocalDate
import java.time.YearMonth

/** Gross breakdown matches the donut. No category or one-off purchase is excluded. */
data class MonthlyFocus(
    val category: String, val amount: Long, val total: Long,
    val priorCategoryTotal: BigInteger?, val priorOtherTotal: BigInteger?
)

data class InvestmentWeek(
    val buys: Int, val sells: Int, val dividends: BigInteger,
    val realized: BigInteger?, val settlements: BigInteger, val unknownSettlements: Int,
    val events: List<InvestmentEvent>
)

object FinanceReview {
    fun month(snapshot: LedgerSnapshot, today: LocalDate): MonthlyFocus? {
        val month = YearMonth.from(today)
        val categories = snapshot.categories.associate { it.id to it.major }
        val cutoff = today.toString()
        val expenses = snapshot.transactions.filter { it.type == TransactionType.EXPENSE && it.date <= cutoff }
        fun groups(period: YearMonth): Map<String, Long> {
            val from = period.atDay(1).toString()
            val through = period.atDay(minOf(period.lengthOfMonth(), today.dayOfMonth)).toString()
            val totals = mutableMapOf<String, Long>()
            for (tx in expenses) if (tx.date in from..through) {
                for (part in SplitTransactions.portions(tx)) {
                    val major = categories[part.categoryId] ?: continue
                    totals[major] = Math.addExact(totals[major] ?: 0L, part.amountMinor)
                }
            }
            return totals
        }
        val current = groups(month)
        val top = current.maxByOrNull { it.value } ?: return null
        val previous = (1L..3L).map { groups(month.minusMonths(it)) }
        val covered = previous.all { it.isNotEmpty() } &&
            expenses.any { it.date <= month.minusMonths(3).atDay(1).toString() }
        val total = current.values.fold(0L) { sum, next -> Math.addExact(sum, next) }
        return MonthlyFocus(top.key, top.value, total,
            if (covered) previous.sumOf { (it[top.key] ?: 0L).toBigInteger() } else null,
            if (covered) previous.sumOf { totals -> totals.filterKeys { it != top.key }.values.sumOf { it.toBigInteger() } } else null)
    }

    /** Trade dates drive holdings and realized gains. Bank settlements and dividends follow actual cash dates. */
    fun investments(snapshot: LedgerSnapshot, start: LocalDate, end: LocalDate): InvestmentWeek? {
        require(start <= end)
        val dates = start.toString()..end.toString()
        val trades = snapshot.investments.filter { (it.kind == InvestmentKind.BUY || it.kind == InvestmentKind.SELL) &&
            it.date <= dates.endInclusive }
        val executed = trades.filter { it.date in dates }
        val settled = trades.filter { it.bankAccountId != null && it.cashDate in dates }
        val dividends = snapshot.investments.filter { it.kind == InvestmentKind.DIVIDEND && it.cashDate in dates }
        if (executed.isEmpty() && settled.isEmpty() && dividends.isEmpty()) return null
        val sold = executed.filter { it.kind == InvestmentKind.SELL }
        val gain = if (sold.isEmpty()) BigInteger.ZERO else
            realized(snapshot, sold.map { it.symbol }.toSet(), start, end)
        return InvestmentWeek(executed.size - sold.size, sold.size, dividends.sumOf { it.amountMinor.toBigInteger() },
            gain, settled.filterNot { it.awaitingTwdSettlement }.sumOf { Investments.bankChange(it).toBigInteger() },
            settled.count { it.awaitingTwdSettlement },
            (executed + settled + dividends).distinctBy { it.id }.sortedByDescending { it.date })
    }

    private fun realized(snapshot: LedgerSnapshot, sold: Set<String>, start: LocalDate, end: LocalDate): BigInteger? {
        val before = Investments.portfolio(snapshot, start.minusDays(1)).positions.associateBy { it.symbol }
        val after = Investments.portfolio(snapshot, end).positions.associateBy { it.symbol }
        var total = BigInteger.ZERO
        for (symbol in sold) {
            val opening = before[symbol]?.let { it.realizedMinor ?: return null } ?: 0L
            val closing = after[symbol]?.realizedMinor ?: return null
            total += closing.toBigInteger() - opening.toBigInteger()
        }
        return total
    }
}
