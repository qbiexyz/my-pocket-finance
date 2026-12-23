package com.qbiexyz.mypocketfinance.backup

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.test.*

class BackupPolicyTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val now = Instant.parse("2026-10-19T15:00:00Z")
    @Test fun exactSlotIsDueButNextSlotAlwaysMeansTomorrow() {
        assertEquals(now, DailyBackupSchedule.latestSlot(now, taipei, 1380))
        assertEquals(now.plus(Duration.ofDays(1)), DailyBackupSchedule.nextSlot(now, taipei, 1380))
        assertEquals(now, DailyBackupSchedule.dueSlot(now, taipei, 1380, now.minusSeconds(60), null))
    }
    @Test fun beforeTodaysTimeSchedulesTodayAndDoesNotBackfillBeforeEnablement() {
        val before = now.minusSeconds(1)
        assertEquals(now, DailyBackupSchedule.nextSlot(before, taipei, 1380))
        assertNull(DailyBackupSchedule.dueSlot(before, taipei, 1380, now.minusSeconds(3600), null))
    }
    @Test fun enableAfterTimeStartsWithNextDay() {
        assertNull(DailyBackupSchedule.dueSlot(now.plusSeconds(30), taipei, 1380, now.plusSeconds(1), null))
    }
    @Test fun multipleMissedDaysCollapseIntoLatestCalendarSlot() {
        val later = now.plus(Duration.ofDays(5)).plusSeconds(3600)
        assertEquals(now.plus(Duration.ofDays(5)), DailyBackupSchedule.dueSlot(later, taipei, 1380, now.minusSeconds(60), now))
    }
    @Test fun completedSlotIsNotRepeatedAndFinishingLateDoesNotShiftNextClockTime() {
        val later = now.plusSeconds(7200)
        assertNull(DailyBackupSchedule.dueSlot(later, taipei, 1380, now.minusSeconds(60), now))
        assertEquals(now.plus(Duration.ofDays(1)), DailyBackupSchedule.nextSlot(later, taipei, 1380))
    }
    @Test fun clockMovesBackWithoutRepeatingCompletedSlot() {
        assertNull(DailyBackupSchedule.dueSlot(now.minusSeconds(1), taipei, 1380, now.minus(Duration.ofDays(3)), now))
    }
    @Test fun localTimezoneControlsTheChosenTime() {
        val utc = ZoneId.of("UTC")
        assertEquals(Instant.parse("2026-10-19T23:00:00Z"), DailyBackupSchedule.nextSlot(now, utc, 1380))
    }
    @Test fun dstChangesKeepLocalHourInsteadOfAddingTwentyFourHours() {
        val zone = ZoneId.of("America/New_York")
        val spring = Instant.parse("2026-03-07T14:00:00Z") // 09:00 before spring-forward.
        assertEquals(Instant.parse("2026-03-08T13:00:00Z"), DailyBackupSchedule.nextSlot(spring, zone, 540))
        val fall = Instant.parse("2026-10-31T13:00:00Z")
        assertEquals(Instant.parse("2026-11-01T14:00:00Z"), DailyBackupSchedule.nextSlot(fall, zone, 540))
    }
    @Test fun invalidTimesAreRejected() {
        listOf(-1,1440).forEach { minute -> assertFailsWith<IllegalArgumentException> { DailyBackupSchedule.nextSlot(now, taipei, minute) } }
    }
}
