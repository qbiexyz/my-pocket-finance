package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.time.LocalDate

internal enum class ReviewKind { FUNDING, USD, BILL, RECURRING, FOREIGN }
internal data class ReviewItem(val kind: ReviewKind, val id: String, val label: String)

/** Derived from open items. Nothing is marked paid or reviewed merely by opening this sheet. */
internal fun reviewItems(snapshot: LedgerSnapshot, today: LocalDate, days: List<AccountForecastDay>) = buildList {
    val cutoff = today.toString()
    val names = snapshot.accounts.associate { it.id to it.name }
    days.filter { it.showInDetails && (it.conservativeMinor.signum() < 0 || it.warnLow) }
        .distinctBy { it.accountId }.forEach {
            add(ReviewItem(ReviewKind.FUNDING, it.accountId, "資金預警 · ${names[it.accountId].orEmpty()}"))
        }
    snapshot.investments.filter { it.awaitingTwdSettlement && it.date <= cutoff }
        .groupBy { it.bankAccountId }.forEach { (id, pending) ->
            if (id != null) add(ReviewItem(ReviewKind.USD, id, "台幣交割款 · ${names[id].orEmpty()}（${pending.size} 筆）"))
        }
    snapshot.planning.cardBills.filter { !it.confirmed && it.closeDate <= cutoff }
        .groupBy { it.cardId }.forEach { (id, bills) ->
            add(ReviewItem(ReviewKind.BILL, id, "信用卡繳款 · ${names[id].orEmpty()}（${bills.size} 期）"))
        }
    val pending = PlanningProjection(snapshot).due(today)
    if (pending.isNotEmpty()) {
        val possible = pending.count { RecurringDuplicates.matches(snapshot, it.rule, it.dueDate).isNotEmpty() }
        val hint = if (possible == 0) "" else " · $possible 筆可能已記"
        add(ReviewItem(ReviewKind.RECURRING, "", "到期固定收支 ${pending.size} 筆$hint"))
    }
    snapshot.transactions.filter { it.foreignCard?.confirmed == false && it.date <= cutoff }.forEach {
        add(ReviewItem(ReviewKind.FOREIGN, it.id, "外幣刷卡 · ${it.date} ${it.title}"))
    }
}

@Composable
internal fun ReviewSheet(items: List<ReviewItem>, close: () -> Unit, open: (ReviewItem) -> Unit) {
    EditorSheet("待核對", close) {
        if (items.isEmpty()) Text("目前沒有待核對項目")
        Column(Modifier.fillMaxWidth().animateContentSize(tween(MOTION_MS)), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items.groupBy { item ->
                when (item.kind) {
                    ReviewKind.FUNDING, ReviewKind.USD -> "資金與交割"
                    ReviewKind.BILL, ReviewKind.RECURRING -> "帳單與固定收支"
                    ReviewKind.FOREIGN -> "外幣刷卡"
                }
            }.forEach { (section, group) ->
                Text(section, color = Muted, style = MaterialTheme.typography.labelLarge)
                group.forEach { item ->
                    key(item.kind, item.id) {
                        OutlinedButton(onClick = { open(item) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("review-${item.kind}-${item.id}")) {
                            Text(item.label, Modifier.weight(1f))
                            Icon(Icons.Default.ChevronRight, null)
                        }
                    }
                }
            }
        }
    }
}
