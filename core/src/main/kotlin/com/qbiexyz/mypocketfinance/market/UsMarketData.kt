package com.qbiexyz.mypocketfinance.market

import com.qbiexyz.mypocketfinance.core.UsInvestments
import kotlinx.serialization.json.*
import okhttp3.Request
import java.io.IOException
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

data class ReferenceFx(val rate: String, val date: LocalDate, val source: String = "Frankfurter")
internal val newYork: ZoneId = ZoneId.of("America/New_York")
data class UsBars(val prices: Map<LocalDate, Long>, val dataThrough: Instant) {
    // Never accept a still-forming session, even if the provider already returns a daily candle.
    fun published(day: LocalDate) = dataThrough >= day.atTime(LocalTime.of(UsSettlementCalendar.closeHour(day) - 1, 59)).atZone(newYork).toInstant()
}

object UsMarketData {
    fun bars(symbol: String, from: LocalDate, through: LocalDate): UsBars {
        require(UsInvestments.validSymbol(symbol) && from <= through && through <= from.plusDays(31))
        val providerSymbol = symbol.replace('-', '.')
        val url = "https://getmarkethistory.com/api/v1/bars/stocks/us/$providerSymbol/1d" +
            "?start=$from&end=$through&format=json&hours=regular&adjust=raw"
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        return TaiwanMarketData.http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("美股行情 HTTP ${response.code}")
            if (response.header("x-hours") != "regular" || response.header("x-feed") != "consolidated") throw IOException("美股行情來源不符")
            val body = response.body ?: throw IOException("美股行情空白")
            if (body.source().request(500_001L)) throw IOException("美股行情超出範圍")
            parseBars(body.string(), providerSymbol, from, through, response.header("x-data-through"))
        }
    }

    internal fun parseBars(body: String, symbol: String, from: LocalDate, through: LocalDate, dataThrough: String?): UsBars =
        readReport {
            val result = Json.parseToJsonElement(body).jsonObject
            val rows = result.getValue("bars").jsonArray
            require(result["next_cursor"] == JsonNull && result.getValue("count").jsonPrimitive.int == rows.size)
            val prices = mutableMapOf<LocalDate, Long>()
            for (row in rows) {
                val record = row.jsonObject
                require(record.getValue("symbol").jsonPrimitive.content == symbol)
                if (record.getValue("is_gap").jsonPrimitive.boolean) continue
                val date = Instant.parse(record.getValue("timestamp").jsonPrimitive.content).atZone(newYork).toLocalDate()
                val close = record.getValue("close").jsonPrimitive.content.toBigDecimal().movePointRight(2)
                    .setScale(0, RoundingMode.HALF_UP).longValueExact()
                require(date in from..through && close > 0 && prices.put(date, close) == null)
            }
            UsBars(prices, Instant.parse(requireNotNull(dataThrough)))
        }

    fun rates(currency: String, from: LocalDate, through: LocalDate): List<ReferenceFx> {
        require(currency in setOf("USD", "CNY", "JPY") && from <= through && through <= from.plusDays(45))
        val url = "https://api.frankfurter.dev/v2/rates?base=$currency&quotes=TWD&from=$from&to=$through"
        return parseRates(TaiwanMarketData.download(url), currency, from, through)
    }

    internal fun parseRates(body: String, currency: String, from: LocalDate, through: LocalDate): List<ReferenceFx> =
        readReport {
            val seen = mutableSetOf<LocalDate>()
            Json.parseToJsonElement(body).jsonArray.map {
                val row = it.jsonObject
                require(row.getValue("base").jsonPrimitive.content == currency && row.getValue("quote").jsonPrimitive.content == "TWD")
                val day = LocalDate.parse(row.getValue("date").jsonPrimitive.content)
                val rate = row.getValue("rate").jsonPrimitive.content
                require(day in from..through && seen.add(day) && UsInvestments.validRate(rate))
                ReferenceFx(rate, day)
            }.sortedBy { it.date }
        }

    private inline fun <T> readReport(block: () -> T): T =
        try { block() } catch (error: RuntimeException) { throw IOException("行情或匯率回應不符", error) }
}
