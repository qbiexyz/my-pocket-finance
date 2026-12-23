package com.qbiexyz.mypocketfinance.ui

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
import java.time.YearMonth

/** All filters are scoped to one drill-down. Closing it restores the original tab's saved state. */
internal data class TransactionRoute(
    val origin: Int, val month: String, val major: String? = null, val account: String? = null,
    val category: String? = null, val start: String? = null, val end: String? = null, val query: String? = null
) : java.io.Serializable {
    val period: MonthRange? get() = start?.let { MonthRange(YearMonth.parse(it), YearMonth.parse(requireNotNull(end))) }
}

@Composable
internal fun FinanceNavigation(page: Int, dueCount: Int, attention: Boolean, onSelect: (Int) -> Unit) {
    NavigationBar(containerColor = Ink, tonalElevation = 0.dp) {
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
                colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedIconColor = Accent, selectedTextColor = Accent, unselectedIconColor = Muted, unselectedTextColor = Muted)
            )
        }
    }
}
