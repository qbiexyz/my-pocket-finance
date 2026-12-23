package com.qbiexyz.mypocketfinance.investment

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.qbiexyz.mypocketfinance.market.TaiwanSettlementCalendar
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.LocalDate

class SettlementCalendarStoreTest {
    @Test fun offlineFallbackRecoversAndRetainsLastVerifiedScheduleAcrossRestart() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_settlement_calendar", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        var time = Instant.parse("2026-12-21T03:00:00Z")
        var online = false
        val calls = mutableListOf<Int>()
        fun store() = SettlementCalendarStore(prefs, { time }) { year ->
            calls += year
            if (!online) throw IOException("offline")
            TaiwanSettlementCalendar.bundled(year)!!.let { it.copy(closed = it.closed + "2026-12-22") }
        }
        try {
            val app = store()
            val trade = LocalDate.parse("2026-12-21")
            app.refresh(trade)
            assertEquals(LocalDate.parse("2026-12-23"), app.estimate(trade))
            assertTrue(app.needsReview(trade))
            app.refresh(trade)
            assertEquals(listOf(2026), calls)

            online = true
            time = time.plusSeconds(16 * 60L)
            app.refresh(trade)
            assertEquals(LocalDate.parse("2026-12-24"), app.estimate(trade))
            assertFalse(app.needsReview(trade))
            online = false
            time = time.plusSeconds(25 * 3600L)
            val restarted = store()
            restarted.refresh(trade)
            assertEquals(LocalDate.parse("2026-12-24"), restarted.estimate(trade))
            assertTrue(restarted.needsReview(trade))
            restarted.refresh(LocalDate.of(2098, 12, 5))
            assertEquals(listOf(2026, 2026, 2026), calls)
        } finally {
            prefs.edit().clear().commit()
        }
        Unit
    }
}
