package com.qbiexyz.mypocketfinance.ui

internal data class BackupStatusSummary(val summary: String, val alerts: List<String>)

/** Ignore intentional disabled state and short offline delays; surface actionable failures. */
internal fun backupNeedsAttention(status: String): Boolean = status.lineSequence().any {
    it.startsWith("備份未完成：") || it.startsWith("連線未完成：") || it.startsWith("已超過 48 小時") ||
        it.startsWith("Excel 待更新：") || it.startsWith("Excel 更新未完成：") ||
        it.startsWith("請重新連線 pCloud") || it.contains("舊檔清理未完成")
}

/** Display projection only; unknown status lines stay visible rather than concealing a new error. */
internal fun backupStatusSummary(status: String, dailyEnabled: Boolean): BackupStatusSummary {
    val lines = status.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    val completed = setOf("最近自動備份", "最近手動備份", "升級前最近備份", "最近成功備份")
    val recent = lines.filter { it.substringBefore("：") in completed }.mapNotNull {
        val raw = it.substringAfter("：", "")
        runCatching { java.time.LocalDateTime.parse(raw.replace(' ', 'T')) }.getOrNull()?.let { raw }
    }.maxOrNull()
    val summary = when {
        recent != null -> "最近成功備份：$recent"
        lines.any { it == "尚未連線 pCloud" } -> "尚未連線 pCloud"
        !dailyEnabled -> "每日備份尚未啟用"
        else -> "尚未完成首次備份"
    }
    val information = listOf("每日 ", "下次預定：", "最近自動備份：", "最近手動備份：", "升級前最近備份：", "最近成功備份：",
        "保留最近 ", "保留最新備份日", "最近 Excel 更新：", "已連線 pCloud", "尚未連線 pCloud", "尚未完成首次備份", "每日備份尚未啟用")
    val alerts = lines.filterNot { line -> information.any { line.startsWith(it) } }
    return BackupStatusSummary(summary, alerts)
}
