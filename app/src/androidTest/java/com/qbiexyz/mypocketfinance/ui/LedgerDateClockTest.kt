package com.qbiexyz.mypocketfinance.ui

import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.qbiexyz.mypocketfinance.core.LedgerDates
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class LedgerDateClockTest {
    @get:Rule val compose = createComposeRule()
    @Test fun visiblePageUpdatesAtMidnightWithoutRelaunching() {
        val instant = AtomicReference(Instant.parse("2026-12-31T15:59:59Z"))
        val clock = object : Clock() {
            override fun getZone(): ZoneId = ZoneId.of("Asia/Taipei")
            override fun withZone(zone: ZoneId): Clock = Clock.fixed(instant(), zone)
            override fun instant(): Instant = instant.get()
        }
        compose.setContent { PocketFinanceTheme { Text(LedgerDates.transactionLabel("2026-12-31", rememberLedgerToday(clock))) } }
        compose.onNodeWithText("今天 · 12/31（四）").assertExists()
        instant.set(Instant.parse("2026-12-31T16:00:01Z"))
        compose.waitUntil(5_000) { compose.onAllNodesWithText("昨天 · 2026/12/31（四）").fetchSemanticsNodes().isNotEmpty() }
    }
}
