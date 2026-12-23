package com.qbiexyz.mypocketfinance.investment

import android.content.Context
import android.content.SharedPreferences
import com.qbiexyz.mypocketfinance.core.UsInvestments
import com.qbiexyz.mypocketfinance.market.ReferenceFx
import com.qbiexyz.mypocketfinance.market.UsMarketData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate

class ReferenceFxStore internal constructor(
    private val prefs: SharedPreferences,
    private val fetch: (String, LocalDate, LocalDate) -> List<ReferenceFx>
) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("reference_fx", Context.MODE_PRIVATE), UsMarketData::rates)

    suspend fun rate(currency: String, day: LocalDate): ReferenceFx? =
        observations(currency, day, day).lastOrNull()

    /** At most seven calendar days of lookback. Each result retains its actual observation date. */
    suspend fun observations(currency: String, from: LocalDate, through: LocalDate): List<ReferenceFx> = withContext(Dispatchers.IO) {
        require(currency in setOf("USD", "JPY", "CNY") && from <= through && through <= from.plusDays(31))
        val start = from.minusDays(7)
        val days = generateSequence(start) { it.plusDays(1) }.takeWhile { it <= through }.toList()
        fun cached() = days.mapNotNull { day ->
            prefs.getString("$currency:$day", null)?.takeIf(UsInvestments::validRate)?.let { ReferenceFx(it, day) }
        }
        val previous = cached()
        val cachedDays = previous.mapTo(mutableSetOf()) { it.date }
        if (days.none { it >= from && it !in cachedDays }) return@withContext previous
        try {
            val incoming = fetch(currency, start, through)
            val editor = prefs.edit()
            incoming.forEach { editor.putString("$currency:${it.date}", it.rate) }
            editor.apply()
            cached()
        } catch (_: IOException) { previous }
    }
}
