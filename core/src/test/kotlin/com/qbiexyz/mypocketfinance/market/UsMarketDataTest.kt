package com.qbiexyz.mypocketfinance.market

import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import kotlin.test.*

class UsMarketDataTest {
    private val monday = LocalDate.parse("2026-11-23")
    private val nextDay = monday.plusDays(1)
    private val sample = """{"count":2,"next_cursor":null,"bars":[
        {"symbol":"BRK.B","timestamp":"2026-11-23T05:00:00Z","close":123.455,"is_gap":false},
        {"symbol":"BRK.B","timestamp":"2026-11-24T05:00:00Z","close":123.455,"is_gap":true}]}"""
    private val cutoff = "2026-11-23T20:59:00Z"

    @Test fun readsRegularPriceToCentsAndOmitsGapFilledBarsAndUnfinishedSessions() {
        val bars = UsMarketData.parseBars(sample, "BRK.B", monday, nextDay, cutoff)
        assertEquals(mapOf(monday to 12_346L), bars.prices)
        assertTrue(bars.published(monday))
        assertFalse(bars.published(nextDay))
        assertFalse(bars.copy(dataThrough = Instant.parse(cutoff).minusSeconds(1)).published(monday))
        val holidayFriday = monday.plusDays(4)
        assertTrue(bars.copy(dataThrough = Instant.parse("2026-11-27T17:59:00Z")).published(holidayFriday))
    }

    @Test fun malformedPartialOrUnidentifiedPagesCannotMarkDatesAsComplete() {
        for (bad in listOf(sample.replace("BRK.B", "ABC"), sample.replace("null", "\"more\""),
                sample.replace("count\":2", "count\":3"), sample.replace("123.455", "-1"))) {
            assertFailsWith<IOException> { UsMarketData.parseBars(bad, "BRK.B", monday, nextDay, cutoff) }
        }
        assertFailsWith<IOException> { UsMarketData.parseBars(sample, "BRK.B", monday, nextDay, null) }
    }

    @Test fun ratesKeepObservationDatesAndRejectWrongCurrenciesAndDuplicateOrFutureRecords() {
        val row = """{"date":"$monday","base":"JPY","quote":"TWD","rate":0.20211}"""
        assertEquals(listOf(ReferenceFx("0.20211", monday)), UsMarketData.parseRates("[$row]", "JPY", monday, nextDay))
        for (bad in listOf("[$row,$row]", "[$row]".replace("TWD", "USD"), "[$row]".replace(monday.toString(), "2026-11-25"))) {
            assertFailsWith<IOException> { UsMarketData.parseRates(bad, "JPY", monday, nextDay) }
        }
    }
}
