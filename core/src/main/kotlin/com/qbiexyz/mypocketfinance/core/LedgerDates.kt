package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate

object LedgerDates {
    fun transactionLabel(date: String, today: LocalDate): String {
        val value = LocalDate.parse(date)
        val relative = when (value) { today -> "今天 · "; today.minusDays(1) -> "昨天 · "; else -> "" }
        val year = if (value.year == today.year) "" else "${value.year}/"
        val weekday = listOf("一", "二", "三", "四", "五", "六", "日")[value.dayOfWeek.value - 1]
        return "$relative$year${value.monthValue}/${value.dayOfMonth}（$weekday）"
    }
}
