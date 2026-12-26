package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.EventNote
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.MonthRange
import com.qbiexyz.mypocketfinance.core.TransactionType
import java.time.YearMonth

/** All filters are scoped to one drill-down. Closing it restores the original tab's saved state. */
internal data class TransactionRoute(
    val origin: Int, val month: String, val major: String? = null, val account: String? = null,
    val category: String? = null, val start: String? = null, val end: String? = null, val query: String? = null,
    val totalsType: TransactionType? = null, val resumeReconciliation: Boolean = false
) : java.io.Serializable {
    // Drilling into a posted total must reconcile with its source, including a budget.
    val recordedOnly: Boolean get() = query == null &&
        ((origin == 0 && start != null) || (origin == 3 && totalsType == TransactionType.EXPENSE))
    val backLabel: String get() = when {
        resumeReconciliation -> "返回對帳"
        query != null -> "返回問帳本"
        origin == 3 -> "返回規劃"
        origin == 2 -> "返回帳戶"
        else -> "返回總覽"
    }
    val period: MonthRange? get() = start?.let { MonthRange(YearMonth.parse(it), YearMonth.parse(requireNotNull(end))) }
}

/** Only retain the write receipt across recreation, never a second copy of the financial data. */
internal data class EntryWrite(val id: String, val updatedAt: String) : java.io.Serializable

/** A weekly notification and a period selected in Overview have different date semantics. */
internal data class ReviewDestination(
    val monday: String? = null, val start: String? = null, val end: String? = null
) : java.io.Serializable {
    val period get() = start?.let { MonthRange(YearMonth.parse(it), YearMonth.parse(requireNotNull(end))) }
    companion object {
        fun selected(period: MonthRange?) = ReviewDestination(
            start = period?.start?.toString(), end = period?.end?.toString()
        )
    }
}

/** Keep the entry action in the bar, outside every list's viewport. */
@Composable
internal fun FinanceBottomBar(
    page: Int, dueCount: Int, attention: Boolean, expanded: Boolean, onEntry: () -> Unit, onSelect: (Int) -> Unit
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { FinanceNavigation(page, dueCount, attention, onSelect) }
        Column(Modifier.width(60.dp).navigationBarsPadding().heightIn(min = 72.dp)
            .testTag("entry-fab").clickable(role = Role.Button, onClick = onEntry)
            .semantics {
                contentDescription = "記一筆"
                stateDescription = if (expanded) "展開" else "收合"
            }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Box(Modifier.size(44.dp).background(Accent, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Add, null, tint = Ink)
            }
            AnimatedVisibility(expanded, enter = fadeIn(tween(MOTION_MS)) + expandVertically(tween(MOTION_MS)),
                exit = fadeOut(tween(MOTION_MS)) + shrinkVertically(tween(MOTION_MS))) {
                Text("記一筆", color = Accent, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun FinanceNavigation(page: Int, dueCount: Int, attention: Boolean, onSelect: (Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val tabWidth = maxWidth / 5
        val center = tabWidth * page + (tabWidth - 56.dp) / 2
        val x = animateDpAsState(center, tween(MOTION_MS), label = "active tab")
        Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(x.value.roundToPx(), 12.dp.roundToPx()) }
            .size(56.dp, 32.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape))
        NavigationBar(containerColor = Color.Transparent, tonalElevation = 0.dp) {
            val labels = listOf("總覽", "交易", "帳戶", "規劃", "設定")
            val icons = listOf(Icons.Default.SpaceDashboard, Icons.AutoMirrored.Filled.ReceiptLong, Icons.Default.AccountBalanceWallet, Icons.AutoMirrored.Filled.EventNote, Icons.Default.Settings)
            labels.forEachIndexed { index, label ->
                NavigationBarItem(
                    selected = page == index, onClick = { onSelect(index) },
                    icon = {
                        if (index == 3 && dueCount > 0) BadgedBox(badge = {
                            Badge(Modifier.testTag("planning-due-badge").semantics { contentDescription = "固定收支待確認 ${if (dueCount > 99) "99 筆以上" else "$dueCount 筆"}" }) { Text(if (dueCount > 99) "99+" else dueCount.toString()) }
                        }) { Icon(icons[index], contentDescription = label) }
                        else if (index == 4 && attention) BadgedBox(badge = {
                            Badge(Modifier.testTag("backup-attention-badge").semantics { contentDescription = "備份需要處理" }) { Text("!") }
                        }) { Icon(icons[index], contentDescription = label) }
                        else Icon(icons[index], contentDescription = label)
                    },
                    label = { Text(label) },
                    colors = NavigationBarItemDefaults.colors(indicatorColor = Color.Transparent,
                        selectedIconColor = Accent, selectedTextColor = Accent, unselectedIconColor = Muted, unselectedTextColor = Muted)
                )
            }
        }
    }
}
