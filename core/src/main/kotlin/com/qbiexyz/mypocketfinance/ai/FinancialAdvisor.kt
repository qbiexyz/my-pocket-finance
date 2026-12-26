package com.qbiexyz.mypocketfinance.ai

import com.qbiexyz.mypocketfinance.core.*
import kotlinx.serialization.Serializable
import java.math.BigInteger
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
    val unknownSettlements: Int = 0,
    val overdueIncome: List<DueOccurrence> = emptyList()
) {
    val overdueIncomeMinor: BigInteger get() = overdueIncome.sumOf { it.rule.amountMinor.toBigInteger() }
    val projectedIfPaid: BigInteger get() = projected.toBigInteger() + overdueIncomeMinor
}
data class WeeklyComparison(val start: LocalDate, val end: LocalDate, val totals: TransactionTotals, val transactions: List<Transaction>)
private const val BASELINE_WEEKS = 4
data class MajorChange(val major: String, val current: Long, val previousTotal: BigInteger) {
    // Compare exact totals before dividing, even when a refund makes the current amount negative.
    val changeNumerator get() = current.toBigInteger() * BASELINE_WEEKS.toBigInteger() - previousTotal
}
data class WeeklyDigest(
    val current: WeeklyComparison, val history: List<WeeklyComparison>, val baselineAvailable: Boolean,
    val changes: List<MajorChange>
) {
    val largestChange get() = changes.maxByOrNull { it.changeNumerator.abs() }
    val largestIncrease get() = changes.maxByOrNull { it.changeNumerator }?.takeIf { it.changeNumerator.signum() > 0 }
    val largestDecrease get() = changes.minByOrNull { it.changeNumerator }?.takeIf { it.changeNumerator.signum() < 0 }
    val previousTotal get() = history.sumOf { it.totals.expenseMinor.toBigInteger() }
    val changeNumerator get() = current.totals.expenseMinor.toBigInteger() * history.size.toBigInteger() - previousTotal
    val topExpenses get() = current.transactions.filter { it.type == TransactionType.EXPENSE }
        .sortedByDescending { it.amountMinor }.take(3)
}

data class DailyDigest(val totals: TransactionTotals, val largestExpense: Transaction?, val transactions: List<Transaction>) {
    val recordCount get() = totals.count
}

object FinancialAdvisor {
    private fun sum(values: Iterable<Long>) = values.sumOf { it.toBigInteger() }.toLongExactCompat()
    private fun difference(first: Long, second: Long) = Math.subtractExact(first, second)

    fun portfolio(snapshot: LedgerSnapshot, asOf: LocalDate): Portfolio =
        Investments.portfolio(snapshot, asOf)

    fun day(snapshot: LedgerSnapshot, today: LocalDate): DailyDigest {
        val date = today.toString()
        val rows = snapshot.transactions.filter { it.date == date }
        return DailyDigest(LedgerInsights.totals(rows),
            rows.filter { it.type == TransactionType.EXPENSE }.maxByOrNull { it.amountMinor }, rows)
    }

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
        // A missed payday is not available money. Keep it out of both the baseline and the reserve comparison.
        val (overdueIncome, recurring) = CashForecast.recurring(snapshot, month.atDay(1), monthEnd, banks)
            .partition { it.rule.type == TransactionType.INCOME && it.dueDate < today.toString() }
        val income = sum(recurring.filter { it.rule.type == TransactionType.INCOME }.map { it.rule.amountMinor })
        val expense = sum(recurring.filter { it.rule.type == TransactionType.EXPENSE }.map { it.rule.amountMinor })
        val projected = sum(listOf(deposits, bookedChange, income, -expense, -additionalCard, -investment))
        return CashProjection(monthEnd, bankBalances, deposits, creditOutstanding, bookedChange, futureTransactions, futureInvestments,
            recurring, income, expense, bookedCard, additionalCard, investment, projected,
            reserve?.takeIf { unknown == 0 }?.let { difference(projected, it) },
            sum(bills.map { it.matchedMinor }),
            sum(recurring.filter { it.rule.type == TransactionType.EXPENSE && it.dueDate < today.toString() }.map { it.rule.amountMinor }),
            unknown, overdueIncome)
    }

    /** A notification identifies its Monday. Opening it later still includes subsequent corrections to that week. */
    fun week(snapshot: LedgerSnapshot, today: LocalDate, weekStart: LocalDate = mondayOf(today)): WeeklyDigest {
        require(weekStart.dayOfWeek == DayOfWeek.MONDAY && weekStart <= today)
        val through = minOf(today, weekStart.plusDays(6))
        val categories = snapshot.categories.associate { it.id to it.major }
        val eligible = snapshot.transactions.filter { it.type == TransactionType.EXPENSE ||
            it.type == TransactionType.REFUND || it.type == TransactionType.INCOME }
        fun period(weeksAgo: Int): WeeklyComparison {
            val start = weekStart.minusWeeks(weeksAgo.toLong())
            val end = through.minusWeeks(weeksAgo.toLong())
            val range = start.toString()..end.toString()
            val rows = eligible.filter { it.date in range }.sortedByDescending { it.date }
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
        val history = (1..BASELINE_WEEKS).map(::period)
        // A stray transfer or a month with no activity is not evidence of four recorded comparison periods.
        val available = eligible.any { it.type != TransactionType.INCOME && it.date <= history.last().start.toString() } &&
            history.all { week -> week.transactions.any { it.type != TransactionType.INCOME } }
        val currentAmounts = categoryTotals(current)
        val changes = if (available && currentAmounts.isNotEmpty()) {
            val prior = history.map(::categoryTotals)
            (currentAmounts.keys + prior.flatMap { it.keys }).sorted().map { major ->
                MajorChange(major, currentAmounts[major] ?: 0L, prior.sumOf { (it[major] ?: 0L).toBigInteger() })
            }.filter { it.changeNumerator.signum() != 0 }
        } else emptyList()
        return WeeklyDigest(current, history, available, changes)
    }

    fun mondayOf(day: LocalDate): LocalDate = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
}
