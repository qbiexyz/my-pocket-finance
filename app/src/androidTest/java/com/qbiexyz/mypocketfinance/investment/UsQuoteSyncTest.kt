package com.qbiexyz.mypocketfinance.investment

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.qbiexyz.mypocketfinance.core.CloseRange
import com.qbiexyz.mypocketfinance.market.ReferenceFx
import com.qbiexyz.mypocketfinance.market.UsBars
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class UsQuoteSyncTest {
    private val monday = LocalDate.parse("2026-11-23")

    @Test fun awaitingOneSymbolNeverBlocksAnotherSymbolOrAnOlderUnprocessedMonth() {
        val stale = CloseRange("AAPL", monday.minusMonths(1), monday.minusMonths(1), 12)
        val fresh = CloseRange("AAPL", monday, monday, 12)
        val other = fresh.copy(symbol = "VOO")
        val pending = listOf(stale, fresh, other)
        assertEquals(other, nextUsRange(pending, null, 10L) { if (it == fresh) 20L else 0L })
        assertEquals(stale, nextUsRange(pending, "$monday:VOO:$monday", 10L) { if (it == fresh) 20L else 0L })
        assertNull(nextUsRange(pending, null, 10L) { 20L })
    }

    @Test fun eighteenNewYorkLocalTimeFollowsSummerAndWinterOffset() {
        assertEquals(monday.minusDays(1), UsQuoteSchedule.eligible(Instant.parse("2026-11-23T22:59:59Z")))
        assertEquals(monday, UsQuoteSchedule.eligible(Instant.parse("2026-11-23T23:00:00Z")))
        assertEquals(LocalDate.parse("2026-07-10"), UsQuoteSchedule.eligible(Instant.parse("2026-07-10T22:00:00Z")))
    }

    @Test fun holidaysCompleteButMissingWeekdaysUnpublishedSessionsAndMissingFxRemainPending() = runBlocking {
        val range = CloseRange("VOO", monday, monday.plusDays(6), 10)
        val lastDay = monday.plusDays(4)
        val prices = mapOf(monday to 101L, monday.plusDays(1) to 102L, lastDay to 103L)
        val bars = UsBars(prices, Instant.parse("2026-11-27T15:00:00Z"))
        val batch = fetchUsBatch(range, { _, _, _ -> bars }) { _, _ -> listOf(ReferenceFx("32.1", monday.plusDays(1))) }
        assertEquals(QuoteBatchResult.FETCH_FAILED, batch.outcome)
        assertEquals(listOf(monday.plusDays(1), monday.plusDays(3), monday.plusDays(5), monday.plusDays(6)), batch.dates.map { it.from })
        assertTrue(batch.dates.all { it.from == it.through && it.generation == 10L })
        assertEquals(102L, batch.prices.single().priceUsdMinor)
        val complete = fetchUsBatch(range, { _, _, _ -> bars.copy(prices = prices + (monday.plusDays(2) to 109L),
            dataThrough = Instant.parse("2026-11-28T00:00:00Z")) }) { _, _ -> listOf(ReferenceFx("32.1", monday)) }
        assertEquals(QuoteBatchResult.COMPLETE, complete.outcome)
        assertEquals(7, complete.dates.size)
        assertEquals(4, complete.prices.size)
        assertEquals(monday.toString(), complete.prices.last().rateDate)
        val weekend = fetchUsBatch(range.copy(from = monday.plusDays(5)), { _, _, _ -> error("不需要行情") }) { _, _ -> error("不需要匯率") }
        assertEquals(2, weekend.dates.size)
    }

    @Test fun offlineUsesDatedPerCurrencyCacheNeverFutureOrStaleFx() = runBlocking {
        val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("fx_quote_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = ReferenceFxStore(prefs) { _, _, _ -> listOf(ReferenceFx("0.20301", monday)) }
        val pastRate = store.rate("JPY", monday)
        assertEquals(ReferenceFx("0.20301", monday), pastRate)
        val offline = ReferenceFxStore(prefs) { _, _, _ -> throw IOException("offline") }
        assertEquals(pastRate, offline.rate("JPY", monday.plusDays(7)))
        assertNull(offline.rate("JPY", monday.plusDays(8)))
        assertNull(offline.rate("JPY", monday.minusDays(1)))
        assertNull(offline.rate("CNY", monday))
        assertTrue(prefs.edit().clear().commit())
    }
}
