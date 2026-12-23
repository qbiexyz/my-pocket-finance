package com.qbiexyz.mypocketfinance.investment

import android.content.Context
import android.content.SharedPreferences
import com.qbiexyz.mypocketfinance.market.SettlementYear
import com.qbiexyz.mypocketfinance.market.TaiwanSettlementCalendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

class SettlementCalendarStore internal constructor(
    private val prefs: SharedPreferences,
    private val now: () -> Instant,
    private val fetch: (Int) -> SettlementYear
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("twse_settlement_calendar", Context.MODE_PRIVATE),
        Instant::now, TaiwanSettlementCalendar::fetch
    )

    fun estimate(trade: LocalDate): LocalDate? {
        val years = mutableMapOf<Int, SettlementYear?>()
        return TaiwanSettlementCalendar.estimate(trade) { year -> years.getOrPut(year) { read(year) } }
    }

    fun needsReview(trade: LocalDate): Boolean {
        val due = estimate(trade) ?: return true
        val today = now().atZone(taipei).toLocalDate()
        return (trade.year..due.year).any { year ->
            val checked = prefs.getLong("checked-$year", 0L)
            val verified = if (checked > 0L) Instant.ofEpochMilli(checked).atZone(taipei).toLocalDate()
                else TaiwanSettlementCalendar.bundledAsOf
            val relevantEnd = minOf(due, LocalDate.of(year, 12, 31))
            relevantEnd > verified && (prefs.getBoolean("failed-$year", false) || verified < today.minusDays(1))
        }
    }

    suspend fun refresh(trade: LocalDate) = withContext(Dispatchers.IO) {
        refreshLock.withLock {
            refreshYear(trade.year)
            val due = estimate(trade)
            if (trade.monthValue == 12 && (due?.year ?: (trade.year + 1)) > trade.year &&
                read(trade.year)?.tradesOn(trade) == true) refreshYear(trade.year + 1)
        }
    }

    private fun refreshYear(year: Int) {
        val time = now()
        val thisYear = time.atZone(taipei).year
        if (year !in 2000..(thisYear + 1)) return
        val checked = prefs.getLong("checked-$year", 0L)
        if (checked > 0 && Instant.ofEpochMilli(checked).atZone(taipei).year > year) return
        val attempted = prefs.getLong("attempted-$year", 0L)
        val retryIn = if (prefs.getBoolean("failed-$year", false)) TimeUnit.MINUTES.toMillis(15)
            else TimeUnit.HOURS.toMillis(6)
        if (attempted > 0L && time.toEpochMilli() - attempted in 0 until retryIn) return
        val edit = prefs.edit().putLong("attempted-$year", time.toEpochMilli())
        try {
            val schedule = fetch(year)
            edit.putString("schedule-$year", Json.encodeToString(SettlementYear.serializer(), schedule))
                .putLong("checked-$year", time.toEpochMilli()).putBoolean("failed-$year", false)
        } catch (_: IOException) {
            edit.putBoolean("failed-$year", true)
        }
        edit.apply()
    }

    private fun read(year: Int): SettlementYear? {
        val cached = prefs.getString("schedule-$year", null)
        if (cached != null) {
            val schedule = runCatching { Json.decodeFromString(SettlementYear.serializer(), cached) }.getOrNull()
            if (schedule?.year == year) return schedule
        }
        return TaiwanSettlementCalendar.bundled(year)
    }

    private companion object {
        val taipei: ZoneId = ZoneId.of("Asia/Taipei")
        val refreshLock = Mutex()
    }
}
