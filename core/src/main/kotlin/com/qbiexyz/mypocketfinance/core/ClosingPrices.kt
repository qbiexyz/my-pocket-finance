package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import java.time.YearMonth
import kotlinx.serialization.Serializable

@Serializable enum class CloseMarket(val label: String) { TWSE("證交所收盤價"), TPEX("櫃買中心收盤價") }
@Serializable data class OfficialClose(val symbol: String, val date: String, val priceMinor: Long, val source: CloseMarket)
/** Unadjusted last regular-session trade, USD cents; reference TWD per USD is dated independently. */
@Serializable data class UsClose(val symbol: String, val date: String, val priceUsdMinor: Long, val usdTwdRate: String, val rateDate: String)
@Serializable data class CloseCoverage(val symbol: String, val from: String, val through: String)
@Serializable data class CloseHistory(
    val startedOn: String? = null,
    val prices: List<OfficialClose> = emptyList(),
    val coverage: List<CloseCoverage> = emptyList(),
    val usPrices: List<UsClose> = emptyList()
)

/** A continuous held period still needing an official response, within one calendar month. */
data class CloseRange(val symbol: String, val from: LocalDate, val through: LocalDate, val generation: Long = 0L)

object ClosingPrices {
    fun validate(history: CloseHistory): String? {
        val start = history.startedOn ?: return if (history.prices.isEmpty() && history.coverage.isEmpty() && history.usPrices.isEmpty()) null else "缺少收盤價追蹤起日"
        if (!Investments.validDate(start)) return "收盤價追蹤起日無效"
        val ids = hashSetOf<Pair<String, String>>()
        if (history.prices.any { !Investments.taiwanSymbol.matches(it.symbol) || !Investments.validDate(it.date) ||
                it.date < start || it.priceMinor <= 0 || !ids.add(it.symbol to it.date) }) return "收盤價資料無效或重複"
        if (history.usPrices.any { !UsInvestments.validSymbol(it.symbol) || !Investments.validDate(it.date) || it.priceUsdMinor <= 0 ||
                !Investments.validDate(it.rateDate) || it.rateDate > it.date || !UsInvestments.validRate(it.usdTwdRate) ||
                !ids.add(it.symbol to it.date) }) return "美股收盤價或歷史匯率資料無效"
        val covered = history.coverage.groupBy { it.symbol }
        for ((symbol, rows) in covered) {
            val us = UsInvestments.validSymbol(symbol)
            if (!us && !Investments.taiwanSymbol.matches(symbol)) return "收盤價同步代號無效"
            var previous = ""
            for (row in rows.sortedBy { it.from }) {
                if (!Investments.validDate(row.from) || !Investments.validDate(row.through) || (!us && row.from < start) ||
                    row.from > row.through || row.from <= previous) return "收盤價同步期間無效或重疊"
                previous = row.through
            }
        }
        for ((symbol, prices) in ids.groupBy({ it.first }, { it.second })) {
            val spans = covered[symbol].orEmpty().sortedBy { it.from }
            var index = 0
            for (date in prices.sorted()) {
                while (index < spans.size && spans[index].through < date) index++
                if (index == spans.size || spans[index].from > date) return "收盤價缺少已同步期間"
            }
        }
        return null
    }

    fun pending(events: List<InvestmentEvent>, start: LocalDate, through: LocalDate,
                coverage: List<CloseCoverage>, generation: Long, usMarket: Boolean = false): List<CloseRange> {
        if (start > through) return emptyList()
        val completed = coverage.groupBy { it.symbol }
        val result = mutableListOf<CloseRange>()
        val trades = events.filter { (it.us != null) == usMarket && (it.kind == InvestmentKind.BUY || it.kind == InvestmentKind.SELL) }.groupBy { it.symbol }
        for ((symbol, rows) in trades) {
            val spans = completed[symbol].orEmpty().sortedBy { it.from }
            fun addHeld(open: LocalDate, close: LocalDate) {
                var next = maxOf(open, start)
                val end = minOf(close, through)
                fun addMissing(from: LocalDate, to: LocalDate) {
                    var day = from
                    while (day <= to) {
                        val last = minOf(YearMonth.from(day).atEndOfMonth(), to)
                        result += CloseRange(symbol, day, last, generation)
                        day = last.plusDays(1)
                    }
                }
                for (span in spans) {
                    if (next > end || span.from > end.toString()) break
                    val last = LocalDate.parse(span.through)
                    if (last < next) continue
                    addMissing(next, LocalDate.parse(span.from).minusDays(1))
                    next = last.plusDays(1)
                }
                addMissing(next, end)
            }
            var shares = 0L
            var opened: LocalDate? = null
            for ((day, executions) in rows.sortedBy { it.date }.groupBy { it.date }) {
                val date = LocalDate.parse(day)
                if (date > through) break
                // Include the sale date and same-day round trips. Group same-day fills to avoid duplicate spans.
                if (opened == null) opened = date
                for (execution in executions) shares = if (execution.kind == InvestmentKind.BUY)
                    Math.addExact(shares, execution.shares) else Math.subtractExact(shares, execution.shares)
                if (shares == 0L) { addHeld(opened, date); opened = null }
            }
            if (opened != null) addHeld(opened, through)
        }
        return result.sortedWith(compareBy({ it.from }, { it.symbol }))
    }

    fun mergeCoverage(previous: List<CloseCoverage>, confirmed: List<CloseRange>): List<CloseCoverage> {
        val rows = previous + confirmed.map { CloseCoverage(it.symbol, it.from.toString(), it.through.toString()) }
        val merged = mutableListOf<CloseCoverage>()
        for (row in rows.sortedWith(compareBy({ it.symbol }, { it.from }))) {
            val last = merged.lastOrNull()
            if (last != null && last.symbol == row.symbol && LocalDate.parse(row.from) <= LocalDate.parse(last.through).plusDays(1)) {
                if (row.through > last.through) merged[merged.lastIndex] = last.copy(through = row.through)
            } else merged += row
        }
        return merged
    }
}
