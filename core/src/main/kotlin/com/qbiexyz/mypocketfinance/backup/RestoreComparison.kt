package com.qbiexyz.mypocketfinance.backup

import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Compare identities, not totals. A newer export timestamp need not contain newer records. */
object RestoreComparison {
    private val format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.of("Asia/Taipei"))

    fun describe(current: LedgerSnapshot, incoming: LedgerSnapshot,
                 today: java.time.LocalDate = java.time.LocalDate.now(ZoneId.of("Asia/Taipei"))): String = buildList {
        val cutoff = today.toString()
        fun latest(data: LedgerSnapshot) =
            data.transactions.asSequence().map { it.date }.filter { it <= cutoff }.maxOrNull() ?: "尚無"
        val stamp = runCatching { format.format(Instant.parse(incoming.exportedAt)) }.getOrNull()
        if (stamp != null) add("備份建立於 $stamp（台北）")
        add("目前 → 還原後")
        add("最後入帳日（不含預登）　${latest(current)} → ${latest(incoming)}")
        add(compare("交易", current.transactions, incoming.transactions) { it.id })
        if (current.investments.isNotEmpty() || incoming.investments.isNotEmpty())
            add(compare("投資", current.investments, incoming.investments, ordered = true) { it.id })
        if (current.accounts != incoming.accounts)
            add(compare("帳戶", current.accounts, incoming.accounts) { it.id })
        val otherChanges = listOfNotNull(
            "分類".takeIf { current.categories != incoming.categories },
            "常用項目".takeIf { current.favorites != incoming.favorites || current.quickNames != incoming.quickNames },
            "規劃與對帳".takeIf { current.planning != incoming.planning },
            "垃圾桶".takeIf { current.trash != incoming.trash },
            "歷史行情".takeIf { current.closeHistory != incoming.closeHistory }
        )
        if (otherChanges.isNotEmpty()) add("另有差異　" + otherChanges.joinToString("、"))
    }.joinToString("\n")

    private fun <T> compare(name: String, before: List<T>, after: List<T>, ordered: Boolean = false, id: (T) -> String): String {
        val old = before.associateBy(id).toMutableMap()
        var changed = 0
        var added = 0
        for (item in after) {
            val prior = old.remove(id(item))
            if (prior == null) added++ else if (item != prior) changed++
        }
        // Storage order breaks ties between same-day fills and may change the cost basis.
        val reordered = if (ordered) {
            val left = before.map(id).toSet()
            val right = after.map(id).toSet()
            left.filter { it in right } != right.filter { it in left }
        } else false
        val details = listOfNotNull(
            "投資順序變更".takeIf { reordered },
            "將移除 ${old.size} 筆".takeIf { old.isNotEmpty() },
            "變更 $changed 筆".takeIf { changed > 0 },
            "新增 $added 筆".takeIf { added > 0 }
        )
        return "$name　${before.size} → ${after.size} 筆" +
            if (details.isEmpty()) " · 無差異" else "\n" + details.joinToString("、")
    }
}
