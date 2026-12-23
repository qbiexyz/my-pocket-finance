package com.qbiexyz.mypocketfinance.ai

import com.qbiexyz.mypocketfinance.core.*
import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters

/** The model interprets intent only. Holdings, user preferences and source rows stay on-device. */
@Serializable enum class AdvisorTopic { CASH, WEEK, POSITION, SOURCES, CLARIFY }
@Serializable data class AdvisorIntent(
    val topic: AdvisorTopic,
    val investment: String = "",
    val security: String = "",
    val clarification: String = ""
) {
    fun validate(): AdvisorIntent {
        require(investment.isEmpty() || topic == AdvisorTopic.CASH && Ledger.parseAmount(investment) >= 0) { "請用新台幣金額重新描述投入金額。" }
        require(security.length <= 80 && (security.isEmpty() || topic == AdvisorTopic.POSITION)) { "請重新指定一個證券代號。" }
        require(clarification.length <= 200 && (topic == AdvisorTopic.CLARIFY) == clarification.isNotBlank()) { "問題需重新確認。" }
        return this
    }
}

data class CashProjection(
    val through: LocalDate, val bankBalances: Map<String, Long>, val deposits: Long, val creditOutstanding: Long,
    val bookedChange: Long, val futureTransactions: List<Transaction>, val futureInvestments: List<InvestmentEvent>,
    val recurring: List<DueOccurrence>, val recurringIncome: Long, val recurringExpense: Long,
    val bookedCardPayments: Long, val additionalCardPayments: Long, val scenario: Long, val projected: Long,
    val reserveDifference: Long?,
    val possibleCardPayments: Long = 0L,
    val overdueExpenses: Long = 0L,
    val unknownSettlements: Int = 0
)
data class WeeklyComparison(val start: LocalDate, val end: LocalDate, val totals: TransactionTotals, val transactions: List<Transaction>)
data class MajorChange(val major: String, val current: Long, val average: Long, val change: Long)
data class WeeklyDigest(
    val current: WeeklyComparison, val history: List<WeeklyComparison>, val baselineAvailable: Boolean,
    val averageExpense: Long, val largestChange: MajorChange?
)

object FinancialAdvisor {
    private fun sum(values: Iterable<Long>) = values.fold(java.math.BigInteger.ZERO) { total, amount -> total + amount.toBigInteger() }.toLongExactCompat()
    private fun difference(first: Long, second: Long) = Math.subtractExact(first, second)
    private fun average(values: List<Long>) = values.fold(BigDecimal.ZERO) { total, amount -> total + amount.toBigDecimal() }
        .divide(values.size.toBigDecimal(), 0, RoundingMode.HALF_UP).longValueExact()

    fun portfolio(snapshot: LedgerSnapshot, asOf: LocalDate): Portfolio =
        Investments.portfolio(snapshot, asOf)

    fun cash(snapshot: LedgerSnapshot, today: LocalDate, investment: Long, reserve: Long?, expectedBankCardPayments: Long?): CashProjection {
        require(investment >= 0 && (reserve == null || reserve >= 0) && (expectedBankCardPayments == null || expectedBankCardPayments >= 0))
        val month = YearMonth.from(today)
        val monthEnd = month.atEndOfMonth()
        val banks = snapshot.accounts.filter { it.kind == AccountKind.BANK }.map { it.id }.toSet()
        val current = Ledger.balancesAsOf(snapshot, today)
        val booked = Ledger.balancesAsOf(snapshot, monthEnd)
        val bankBalances = current.filterKeys { it in banks }
        val deposits = sum(bankBalances.values)
        val creditOutstanding = sum(snapshot.accounts.filter { it.kind == AccountKind.CREDIT }.map { current.getValue(it.id).coerceAtLeast(0) })
        val bookedChange = difference(sum(booked.filterKeys { it in banks }.values), deposits)
        fun upcoming(date: String) = date > today.toString() && date <= monthEnd.toString()
        val futureTransactions = snapshot.transactions.filter { upcoming(it.date) && (it.fromAccountId in banks || it.toAccountId in banks) }
            .sortedWith(compareBy<Transaction> { it.date }.thenBy { it.id })
        val futureInvestments = snapshot.investments.filter { upcoming(it.cashDate) && it.bankAccountId in banks && Investments.bankChange(it) != 0L }
            .sortedBy { it.cashDate }
        val bookedCard = sum(futureTransactions.filter { it.type == TransactionType.REPAYMENT && it.fromAccountId in banks }.map { it.amountMinor })
        val bills = if (expectedBankCardPayments == null) CardStatements.projections(snapshot, today)
            .filter { it.bill.dueDate <= monthEnd.toString() } else emptyList()
        val additionalCard = expectedBankCardPayments?.let { difference(it, bookedCard).coerceAtLeast(0) }
            ?: sum(bills.map { it.remainingMinor })
        val unknown = snapshot.investments.count { it.awaitingTwdSettlement && it.bankAccountId in banks && it.cashDate <= monthEnd.toString() }
        val recurring = CashForecast.recurring(snapshot, month.atDay(1), monthEnd, banks)
        val income = sum(recurring.filter { it.rule.type == TransactionType.INCOME }.map { it.rule.amountMinor })
        val expense = sum(recurring.filter { it.rule.type == TransactionType.EXPENSE }.map { it.rule.amountMinor })
        val projected = sum(listOf(deposits, bookedChange, income, -expense, -additionalCard, -investment))
        return CashProjection(monthEnd, bankBalances, deposits, creditOutstanding, bookedChange, futureTransactions, futureInvestments,
            recurring, income, expense, bookedCard, additionalCard, investment, projected,
            reserve?.takeIf { unknown == 0 }?.let { difference(projected, it) },
            sum(bills.map { it.matchedMinor }),
            sum(recurring.filter { it.rule.type == TransactionType.EXPENSE && it.dueDate < today.toString() }.map { it.rule.amountMinor }),
            unknown)
    }

    fun week(snapshot: LedgerSnapshot, today: LocalDate): WeeklyDigest {
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val categories = snapshot.categories.associate { it.id to it.major }
        fun period(weeksAgo: Int): WeeklyComparison {
            val start = monday.minusWeeks(weeksAgo.toLong())
            val end = today.minusWeeks(weeksAgo.toLong())
            val rows = snapshot.transactions.filter { it.date in start.toString()..end.toString() &&
                it.type in setOf(TransactionType.EXPENSE, TransactionType.REFUND, TransactionType.INCOME) }.sortedByDescending { it.date }
            return WeeklyComparison(start, end, LedgerInsights.totals(rows), rows)
        }
        fun categoryTotals(week: WeeklyComparison): Map<String, Long> {
            val totals = mutableMapOf<String, Long>()
            week.transactions.filter { it.type != TransactionType.INCOME }.forEach { tx ->
                for (part in SplitTransactions.portions(tx)) {
                    val major = categories[part.categoryId] ?: continue
                    val amount = if (tx.type == TransactionType.REFUND) -part.amountMinor else part.amountMinor
                    totals[major] = Math.addExact(totals[major] ?: 0L, amount)
                }
            }
            return totals
        }
        val current = period(0)
        val history = (1..4).map(::period)
        val available = snapshot.transactions.minOfOrNull { it.date }?.let { it <= history.last().start.toString() } == true
        val currentAmounts = categoryTotals(current)
        val prior = history.map(::categoryTotals)
        val largest = if (available) (currentAmounts.keys + prior.flatMap { it.keys }).sorted().map { major ->
            val amount = currentAmounts[major] ?: 0L
            val average = average(prior.map { it[major] ?: 0L })
            MajorChange(major, amount, average, difference(amount, average))
        }.maxByOrNull { it.change.toBigInteger().abs() }?.takeIf { it.change != 0L } else null
        return WeeklyDigest(current, history, available, average(history.map { it.totals.expenseMinor }), largest)
    }
}
