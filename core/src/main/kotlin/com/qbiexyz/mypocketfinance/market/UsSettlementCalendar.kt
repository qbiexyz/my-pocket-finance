package com.qbiexyz.mypocketfinance.market

import com.qbiexyz.mypocketfinance.core.InvestmentKind
import java.time.DayOfWeek
import java.time.LocalDate

/** E.SUN regular US orders: estimated Taiwan bank posting, distinct from US market settlement. */
object UsSettlementCalendar {
    // NYSE published holiday schedules. A weekday holiday on either side needs the broker's cash date.
    private val marketHolidays = mapOf(
        2024 to setOf("01-01", "01-15", "02-19", "03-29", "05-27", "06-19", "07-04", "09-02", "11-28", "12-25"),
        2025 to setOf("01-01", "01-09", "01-20", "02-17", "04-18", "05-26", "06-19", "07-04", "09-01", "11-27", "12-25"),
        2026 to setOf("01-01", "01-19", "02-16", "04-03", "05-25", "06-19", "07-03", "09-07", "11-26", "12-25"),
        2027 to setOf("01-01", "01-18", "02-15", "03-26", "05-31", "06-18", "07-05", "09-06", "11-25", "12-24"),
        2028 to setOf("01-17", "02-21", "04-14", "05-29", "06-19", "07-04", "09-04", "11-23", "12-25")
    )
    private val earlyCloses = setOf("2024-07-03", "2024-11-29", "2024-12-24", "2025-07-03", "2025-11-28",
        "2025-12-24", "2026-11-27", "2026-12-24", "2027-11-26", "2028-07-03", "2028-11-24")
    // Additional Federal Reserve holidays on which US equities can trade.
    private val bankOnlyHolidays = setOf("2026-10-12", "2026-11-11", "2027-10-11", "2027-11-11")

    fun estimate(trade: LocalDate, kind: InvestmentKind): LocalDate? {
        var remaining = when (kind) {
            InvestmentKind.BUY -> 1
            InvestmentKind.SELL -> 2
            else -> return null
        }
        if (weekend(trade) || !ordinaryDay(trade)) return null
        var day = trade
        while (remaining > 0) {
            day = day.plusDays(1)
            if (weekend(day)) continue
            if (!ordinaryDay(day)) return null
            remaining--
        }
        return day
    }

    private fun weekend(day: LocalDate) = day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY
    fun knownMarketClosure(day: LocalDate) = weekend(day) || marketHolidays[day.year]?.contains(day.toString().substring(5)) == true
    internal fun closeHour(day: LocalDate) = if (day.toString() in earlyCloses) 13 else 16

    private fun ordinaryDay(day: LocalDate): Boolean {
        if (day.year !in 2026..2027) return false
        val holidays = marketHolidays[day.year] ?: return false
        return day.toString().substring(5) !in holidays && day.toString() !in bankOnlyHolidays &&
            TaiwanSettlementCalendar.bundled(day.year)?.settlesOn(day) == true
    }
}
