package com.qbiexyz.mypocketfinance.investment

import android.database.sqlite.SQLiteDatabase
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.market.TaiwanClose
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.LocalDate

class QuoteSyncTest {
    private val first = LocalDate.parse("2026-11-23")
    private val last = first.plusDays(1)

    @Test fun eveningCutoffUsesTaipeiRegardlessOfDeviceZone() {
        assertEquals(first, QuoteSyncSchedule.eligibleDate(Instant.parse("2026-11-24T09:59:59Z")))
        assertEquals(last, QuoteSyncSchedule.eligibleDate(Instant.parse("2026-11-24T10:00:00Z")))
    }

    @Test fun disconnectedThenAvailableBackfillsEachHeldDateAndSharesMarketRequests() = runBlocking {
        val ranges = listOf("0050", "009826").map { CloseRange(it, first, last, 17) }
        val saved = mutableListOf<OfficialClose>()
        val write: suspend (List<CloseRange>, List<OfficialClose>) -> Boolean = { days, prices ->
            assertTrue(days.all { it.from == it.through && it.generation == 17L })
            saved.addAll(prices)
            true
        }
        assertEquals(QuoteBatchResult.FETCH_FAILED, syncCloseBatch(ranges, last, { _, _ -> throw IOException() }, write))
        assertTrue(saved.isEmpty())
        val calls = mutableListOf<Pair<LocalDate, CloseMarket>>()
        assertEquals(QuoteBatchResult.COMPLETE, syncCloseBatch(ranges, last, { day, market ->
            calls += day to market
            if (market == CloseMarket.TWSE) ranges.map { TaiwanClose(it.symbol, "ETF", day, 1200, market) }
            else emptyList()
        }, write))
        assertEquals(4, calls.size)
        assertEquals(4, saved.distinctBy { it.symbol to it.date }.size)
        assertEquals(last.toString(), saved.first().date)
    }

    @Test fun noRowsUntilPublicationAndHolidayConfirmedOnlyByLaterSession() = runBlocking {
        val range = CloseRange("0050", first, first)
        val written = mutableListOf<CloseRange>()
        val save: suspend (List<CloseRange>, List<OfficialClose>) -> Boolean = { days, prices ->
            assertTrue(prices.isEmpty())
            written += days
            true
        }
        assertEquals(QuoteBatchResult.AWAITING_REPORT, syncCloseBatch(listOf(range), first, { _, _ -> emptyList() }, save))
        assertTrue(written.isEmpty())
        assertEquals(QuoteBatchResult.COMPLETE, syncCloseBatch(listOf(range), last, { day, market ->
            if (day == last) listOf(TaiwanClose("1234", "published", day, 100, market)) else emptyList()
        }, save))
        assertEquals(listOf(range), written)
    }

    @Test fun databaseWriteFailureLeavesTheRangeRetryableAndCancellationPropagates() = runBlocking {
        val pending = listOf(CloseRange("0050", first, first))
        val fetch = { date: LocalDate, market: CloseMarket ->
            if (market == CloseMarket.TWSE) listOf(TaiwanClose("0050", "ETF", date, 8000, market)) else emptyList()
        }
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE close_price (price INTEGER NOT NULL)")
            assertEquals(QuoteBatchResult.SAVE_FAILED, syncCloseBatch(pending, first, fetch, { _, _ ->
                db.execSQL("INSERT INTO close_price VALUES (NULL)")
                true
            }))
            assertEquals(QuoteBatchResult.COMPLETE, syncCloseBatch(pending, first, fetch, { _, prices ->
                db.execSQL("INSERT INTO close_price VALUES (?)", arrayOf(prices.single().priceMinor))
                true
            }))
        }
        val cancelled = CancellationException("cancel update")
        try {
            syncCloseBatch(pending, first, fetch, { _, _ -> throw cancelled })
            fail("Cancellation must reach WorkManager")
        } catch (failure: CancellationException) {
            assertSame(cancelled, failure)
        }
    }

    @Test fun oneMarketFailureDoesNotDiscardVerifiedCloseOrSealMissingSymbol() = runBlocking {
        val pending = listOf("0050", "6488").map { CloseRange(it, first, first) }
        val written = mutableListOf<String>()
        assertEquals(QuoteBatchResult.FETCH_FAILED, syncCloseBatch(pending, first, { day, market ->
            if (market == CloseMarket.TPEX) throw IOException()
            listOf(TaiwanClose("0050", "元大台灣50", day, 8900, market))
        }, { days, _ -> written += days.map { it.symbol }; true }))
        assertEquals(listOf("0050"), written)
    }

    @Test fun longOfflineGapIsSavedInRestartableBatchesWithLatestValuationFirst() = runBlocking {
        val end = first.plusDays(12)
        val trades = listOf(InvestmentEvent("buy", first.toString(), InvestmentKind.BUY,
            symbol = "0050", shares = 7, priceMinor = 8000))
        var coverage = emptyList<CloseCoverage>()
        val saved = mutableListOf<String>()
        repeat(3) { batch ->
            val pending = ClosingPrices.pending(trades, first, end, coverage, 9)
            val finished = syncCloseBatch(pending, end, { date, market ->
                if (market == CloseMarket.TWSE) listOf(TaiwanClose("0050", "ETF", date, 8001, market)) else emptyList()
            }, { ranges, prices ->
                coverage = ClosingPrices.mergeCoverage(coverage, ranges)
                saved.addAll(prices.map { it.date })
                true
            })
            assertEquals(if (batch == 2) QuoteBatchResult.COMPLETE else QuoteBatchResult.BACKLOG, finished)
        }
        assertEquals(end.toString(), saved.first())
        assertEquals(13, saved.size)
        assertEquals(13, saved.distinct().size)
        assertTrue(ClosingPrices.pending(trades, first, end, coverage, 9).isEmpty())
    }
}
