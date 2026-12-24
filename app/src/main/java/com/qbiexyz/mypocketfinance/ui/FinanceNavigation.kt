package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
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
    val totalsType: TransactionType? = null
) : java.io.Serializable {
    // Summary drill-downs exclude pre-entered amounts. AI and account routes have their own date rules.
    val recordedOnly: Boolean get() = origin == 0 && query == null && start != null
    val backLabel: String get() = when {
        query != null -> "返回問帳本"
        origin == 3 -> "返回規劃"
        origin == 2 -> "返回帳戶"
        else -> "返回總覽"
    }
    val period: MonthRange? get() = start?.let { MonthRange(YearMonth.parse(it), YearMonth.parse(requireNotNull(end))) }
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
