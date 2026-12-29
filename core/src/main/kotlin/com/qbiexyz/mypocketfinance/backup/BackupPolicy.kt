package com.qbiexyz.mypocketfinance.backup

import java.time.Instant
import java.time.ZoneId

/** Calendar slots are independent of manual backups and of the time an upload finally finishes. */
object DailyBackupSchedule {
    const val DEFAULT_MINUTE = 23 * 60
    fun latestSlot(now: Instant, zone: ZoneId, minuteOfDay: Int): Instant {
        require(minuteOfDay in 0..1439)
        val date = now.atZone(zone).toLocalDate()
        fun at(day: java.time.LocalDate) = day.atTime(minuteOfDay / 60, minuteOfDay % 60).atZone(zone).toInstant()
        val today = at(date)
        return if (today <= now) today else at(date.minusDays(1))
    }
    fun nextSlot(now: Instant, zone: ZoneId, minuteOfDay: Int): Instant {
        require(minuteOfDay in 0..1439)
        val date = now.atZone(zone).toLocalDate()
        val today = date.atTime(minuteOfDay / 60, minuteOfDay % 60).atZone(zone).toInstant()
        return if (today > now) today else date.plusDays(1).atTime(minuteOfDay / 60, minuteOfDay % 60).atZone(zone).toInstant()
    }
    fun dueSlot(now: Instant, zone: ZoneId, minuteOfDay: Int, enabledAt: Instant, completedSlot: Instant?): Instant? =
        latestSlot(now, zone, minuteOfDay).takeIf { it >= enabledAt && (completedSlot == null || it > completedSlot) }
}

data class BackupFileInfo(val name: String, val bytes: Long? = null, val createdAt: Instant? = null, val version: String? = null)
