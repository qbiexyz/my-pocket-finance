package com.qbiexyz.mypocketfinance.core

import com.qbiexyz.mypocketfinance.market.TaiwanSettlementCalendar
import com.qbiexyz.mypocketfinance.market.UsSettlementCalendar
import java.math.BigInteger
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

data class MonthEndWorth(
    val date: LocalDate, val totalMinor: BigInteger?, val missingQuotes: List<String>, val unknownSettlement: Boolean,
    val depositsMinor: BigInteger? = null, val cardDebtMinor: BigInteger? = null,
    val brokerCashMinor: Long? = null, val securitiesValueMinor: Long? = null,
    val settlementsMinor: BigInteger? = null, val estimatedFromTrade: List<String> = emptyList()
)

object MonthEndNetWorth {
    fun history(snapshot: LedgerSnapshot, today: LocalDate, months: Int): List<MonthEndWorth> {
        require(months == 6 || months == 12)
        // Opening balances are undated. Do not fabricate a history before the first dated ledger evidence.
        val first = listOfNotNull(snapshot.transactions.minOfOrNull { it.date }, snapshot.investments.minOfOrNull { it.date },
            snapshot.planning.reconciliations.minOfOrNull { Instant.parse(it.checkedAt).atZone(ZoneId.of("Asia/Taipei")).toLocalDate().toString() }
        ).minOrNull() ?: return emptyList()
        val current = YearMonth.from(today)
        val dates = (months downTo 1).map { current.minusMonths(it.toLong()).atEndOfMonth() }.filter { it.toString() >= first }
        if (dates.isEmpty()) return emptyList()
        val transactionsByDate = Ledger.balancesAsOf(snapshot, dates)
        return dates.map { evaluate(snapshot, it, transactionsByDate.getValue(it), monthEnd = true) }
    }

    /** Use the latest known mark for today. Historical points require verified close coverage. */
    fun today(snapshot: LedgerSnapshot, today: LocalDate): MonthEndWorth =
        evaluate(snapshot, today, Ledger.balancesAsOf(snapshot, today), monthEnd = false)

    private fun evaluate(snapshot: LedgerSnapshot, date: LocalDate, balances: Map<String, Long>, monthEnd: Boolean): MonthEndWorth {
        var cash = BigInteger.ZERO
        var debt = BigInteger.ZERO
        for (account in snapshot.accounts) {
            val value = balances.getValue(account.id).toBigInteger()
            if (account.kind == AccountKind.CREDIT) debt += value else cash += value
        }
        val portfolio = Investments.portfolio(snapshot, date)
        val holdings = portfolio.positions.filter { it.shares > 0 }
        val missing = holdings.filter {
            it.marketValueMinor == null || (monthEnd && !hasClosingValue(it, date, snapshot.closeHistory))
        }.map { it.symbol }
        val estimated = holdings.filter { it.priceSource == "成交價" }.map { it.symbol }
        val unconfirmed = snapshot.investments.any { it.date <= date.toString() && it.awaitingTwdSettlement }
        val settlements = if (unconfirmed) null else pendingSettlements(snapshot.investments, balances, date)
            .values.flatten().fold(BigInteger.ZERO) { sum, day -> sum + day.netMinor }
        val value = portfolio.securitiesValueMinor.takeIf { missing.isEmpty() }
        val total = if (value == null || settlements == null) null else
            cash - debt + settlements + portfolio.brokerCashMinor.toBigInteger() + value.toBigInteger()
        return MonthEndWorth(date, total, missing, unconfirmed, cash, debt, portfolio.brokerCashMinor, value, settlements, estimated)
    }

    private fun hasClosingValue(position: InvestmentPosition, end: LocalDate, history: CloseHistory): Boolean {
        val priceDay = position.priceDate?.let(LocalDate::parse) ?: return false
        val first = end.withDayOfMonth(1)
        if (priceDay < first || position.marketValueMinor == null || position.priceSource == "成交價") return false
        if (position.us != null && position.us.rateDate.orEmpty() < first.toString()) return false
        // Keep the most recent price when the remaining dates were checked or the market was closed.
        var day = priceDay
        while (day < end) {
            day = day.plusDays(1)
            val closed = if (position.us != null) UsSettlementCalendar.knownMarketClosure(day) else
                TaiwanSettlementCalendar.bundled(day.year)?.let { !it.tradesOn(day) } ?:
                    (day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY)
            if (!closed && history.coverage.none { it.symbol == position.symbol && day.toString() in it.from..it.through }) return false
        }
        return true
    }
}
