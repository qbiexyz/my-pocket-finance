package com.qbiexyz.mypocketfinance.planning

import java.time.ZonedDateTime
import kotlin.test.*

class ReviewClockTest {
    private val sunday = ZonedDateTime.of(2027, 1, 3, 22, 0, 0, 0, ReviewClock.zone)

    @Test fun sundayNightKeepsMondayEvenAcrossNewYear() {
        assertNull(ReviewClock.due(sunday.minusSeconds(1)))
        assertEquals(sunday, ReviewClock.next(sunday.minusSeconds(1)))
        assertEquals("2026-12-28", ReviewClock.due(sunday)?.toString())
        assertEquals(ReviewClock.due(sunday), ReviewClock.due(sunday.withZoneSameInstant(java.time.ZoneOffset.UTC)))
    }

    @Test fun quietHoursOnlyCatchUpTheLastWeekOnMonday() {
        assertNull(ReviewClock.due(sunday.plusHours(1)))
        assertEquals(sunday.plusHours(10), ReviewClock.next(sunday.plusMinutes(75)))
        assertEquals(ReviewClock.due(sunday), ReviewClock.due(sunday.plusHours(10)))
        assertNull(ReviewClock.due(sunday.plusDays(1)))
        assertEquals(sunday.plusWeeks(1), ReviewClock.next(sunday.plusHours(10)))
        assertEquals(sunday.plusWeeks(1), ReviewClock.next(sunday.plusDays(6)))
    }
}
