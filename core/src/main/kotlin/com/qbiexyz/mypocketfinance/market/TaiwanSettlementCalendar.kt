package com.qbiexyz.mypocketfinance.market

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.IOException
import java.time.DayOfWeek
import java.time.LocalDate

@Serializable
data class SettlementYear(
    val year: Int, val closed: Set<String>, val settlementOnly: Set<String>, val trading: Set<String>
) {
    fun settlesOn(date: LocalDate): Boolean {
        if (date.year != year) return false
        val day = date.toString()
        return day !in closed && (day in settlementOnly || day in trading ||
            date.dayOfWeek !in setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY))
    }

    fun tradesOn(date: LocalDate) = settlesOn(date) && date.toString() !in settlementOnly
}

object TaiwanSettlementCalendar {
    fun estimate(trade: LocalDate, calendar: (Int) -> SettlementYear?): LocalDate? {
        if (calendar(trade.year)?.tradesOn(trade) != true) return null
        var remaining = 2
        var date = trade
        // An implausibly long closure warrants checking with the broker.
        repeat(30) {
            date = date.plusDays(1)
            val year = calendar(date.year) ?: return null
            if (year.settlesOn(date)) {
                remaining--
                if (remaining == 0) return date
            }
        }
        return null
    }

    fun fetch(year: Int): SettlementYear {
        val annual = TaiwanMarketData.download("https://www.twse.com.tw/rwd/zh/holidaySchedule/holidaySchedule?date=${year}0101&response=json")
        // The annual calendar lists planned holidays. Market-wide typhoon closures are announced separately.
        val notices = TaiwanMarketData.download("https://www.twse.com.tw/rwd/zh/news/newsList?startDate=${year - 1}1231&endDate=${year}1231&tag=%E4%BC%91%E5%B8%82&response=json")
        return parse(year, annual, notices)
    }

    internal fun parse(year: Int, annual: String, notices: String): SettlementYear = try {
        val schedule = Json.parseToJsonElement(annual).jsonObject
        require(schedule.text("stat").equals("ok", true) && schedule.text("queryYear") == year.toString())
        require(schedule.text("title").substringBefore(' ') == (year - 1911).toString())
        val rows = schedule["data"]!!.jsonArray
        val fields = schedule["fields"]!!.jsonArray.map { it.jsonPrimitive.content }
        val dateAt = fields.indexOf("日期")
        val nameAt = fields.indexOf("名稱")
        require(rows.size >= 8 && rows.size == schedule.text("total").toInt() && dateAt >= 0 && nameAt >= 0)
        val closed = mutableSetOf<String>()
        val settlement = mutableSetOf<String>()
        val open = mutableSetOf<String>()
        val seen = mutableSetOf<LocalDate>()
        for (row in rows) {
            val date = LocalDate.parse(row.jsonArray[dateAt].jsonPrimitive.content)
            val label = row.jsonArray[nameAt].jsonPrimitive.content.trim()
            require(date.year == year && seen.add(date) && label.isNotEmpty())
            when {
                "僅辦理結算交割" in label -> settlement += date.toString()
                "開始交易日" in label || "最後交易日" in label || label == "補行交易日" -> open += date.toString()
                else -> closed += date.toString()
            }
        }
        require(open.isNotEmpty() && closed.isNotEmpty())
        val news = Json.parseToJsonElement(notices).jsonObject
        val newsRows = news["data"]!!.jsonArray
        require(news.text("stat").equals("ok", true) && newsRows.size == news.text("totalCount").toInt())
        val titleAt = news["fields"]!!.jsonArray.indexOfFirst { it.jsonPrimitive.content == "標題" }
        require(titleAt >= 0)
        for (row in newsRows) {
            val title = row.jsonArray[titleAt].jsonPrimitive.content
            if ("集中交易市場" !in title || "休市" !in title) continue
            // Only a dated, all-market closure notice overrides the trading/settlement calendar.
            // If the exchange changes its notice format, keep the previous cache and flag it for review.
            val match = exceptionalClose.matchEntire(title.trim()) ?: error("Unrecognized market closure")
            val noticeYear = match.groupValues[1].toInt() + 1911
            if (noticeYear == year) closed += LocalDate.of(year, match.groupValues[2].toInt(), match.groupValues[3].toInt()).toString()
        }
        SettlementYear(year, closed, settlement, open)
    } catch (e: RuntimeException) { throw IOException("無法確認證交所交割行事曆", e) }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private val exceptionalClose = Regex("""(?:臺灣|台灣)證券交易所集中交易市場\s*(\d{2,3})年\s*(\d{1,2})月\s*(\d{1,2})日\s*(?:全日休市|休市一天)[。！]?""")

    // Derived from TWSE holidaySchedule and all-market closure notices, verified 2026-11-27.
    val bundledAsOf: LocalDate = LocalDate.of(2026, 11, 27)
    private fun year(year: Int, closed: String, settlement: String, trading: String): SettlementYear {
        fun days(values: String) = values.split(' ').mapTo(mutableSetOf()) { "$year-$it" }
        return SettlementYear(year, days(closed), days(settlement), days(trading))
    }
    private val bundled = listOf(
        year(2025, "01-01 01-27 01-28 01-29 01-30 01-31 02-28 04-03 04-04 05-01 05-30 05-31 09-28 09-29 10-06 10-10 10-24 10-25 12-25",
            "01-23 01-24", "01-02 01-22 02-03"),
        year(2026, "01-01 02-15 02-16 02-17 02-18 02-19 02-20 02-27 02-28 04-03 04-04 04-05 04-06 05-01 06-19 07-10 09-25 09-28 10-09 10-10 10-23 10-25 10-26 12-25",
            "02-12 02-13", "01-02 02-11 02-23"),
        year(2027, "01-01 02-04 02-05 02-06 02-07 02-08 02-09 02-10 02-28 03-01 04-04 04-05 04-06 04-30 05-01 06-09 09-15 09-28 10-10 10-11 10-25 12-24 12-25 12-31",
            "02-02 02-03", "01-04 02-01 02-11")
    ).associateBy { it.year }
    fun bundled(year: Int): SettlementYear? = bundled[year]
}
