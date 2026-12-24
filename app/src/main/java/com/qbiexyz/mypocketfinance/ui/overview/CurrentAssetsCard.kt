package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*

@Composable
internal fun CurrentAssetsCard(snapshot: LedgerSnapshot, compact: Boolean = false, onNetWorth: (() -> Unit)? = null) {
    val format = moneyFormatter()
    val asOf = rememberLedgerToday()
    val hidden = LocalAmountsHidden.current
    val result = remember(snapshot, asOf) { runCatching { MonthEndNetWorth.today(snapshot, asOf) } }
    var showInfo by rememberSaveable { mutableStateOf(false) }
    fun display(amount: java.math.BigInteger) = if (hidden) "••••" else money(amount)
    Card(Modifier.fillMaxWidth().testTag("current-assets"), shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primaryContainer, Panel)))
            .padding(start = 20.dp, end = 14.dp, top = 4.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("存款與現金", Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.titleSmall)
                IconButton(onClick = { showInfo = true }, modifier = Modifier.size(48.dp).testTag("assets-info")) {
                    Icon(Icons.Default.Info, "目前資金計算說明", Modifier.size(18.dp), tint = Muted)
                }
            }
            result.fold(onSuccess = { assets ->
                val deposits = requireNotNull(assets.depositsMinor)
                val debt = requireNotNull(assets.cardDebtMinor)
                val net = deposits - debt
                AmountText("NT$ ${display(deposits)}", color = if (deposits.signum() < 0) Coral else Paper,
                    style = if (compact) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineLarge)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("today-worth")
                    .clickable(enabled = onNetWorth != null) { onNetWorth?.invoke() }, verticalAlignment = Alignment.CenterVertically) {
                    Text("今日淨資產", color = Accent, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.width(10.dp))
                    AmountText(assets.totalMinor?.let { if (hidden) "NT$ ••••" else "NT$ ${estimatedTwd(it)}" } ?: "待補資料", Modifier.weight(1f).wrapContentWidth(Alignment.End),
                        color = if (assets.totalMinor != null) Paper else Caution, style = MaterialTheme.typography.titleMedium)
                    if (onNetWorth != null) Icon(Icons.Default.ChevronRight, "查看淨資產變化", tint = Muted)
                }
                if (assets.unknownSettlement) Text("美股台幣交割金額待確認", color = Caution, style = MaterialTheme.typography.bodySmall)
                if (assets.missingQuotes.isNotEmpty()) Text("缺估值或匯率 · ${assets.missingQuotes.joinToString("、")}", color = Caution, style = MaterialTheme.typography.bodySmall)
                if (assets.totalMinor != null && assets.estimatedFromTrade.isNotEmpty())
                    Text("部分持股暫用成交價估算", color = Muted, style = MaterialTheme.typography.bodySmall)
                if (compact || hidden || debt.signum() != 0)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("信用卡未繳", color = Muted, style = MaterialTheme.typography.bodySmall)
                        AmountText("NT$ ${display(debt)}", Modifier.weight(1f).wrapContentWidth(Alignment.End),
                            color = if (debt.signum() > 0) Coral else Muted, style = MaterialTheme.typography.bodyMedium)
                        if (onNetWorth != null) Spacer(Modifier.width(24.dp))
                    }
                if (compact) {
                    ExpandableDetails("資金明細", "assets-details") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("扣除卡債後", color = Muted, style = MaterialTheme.typography.labelMedium)
                            AmountText(display(net), style = MaterialTheme.typography.titleMedium)
                            Text("券商現金 ${format(requireNotNull(assets.brokerCashMinor))}")
                            Text("持股市值 " + (assets.securitiesValueMinor?.let(format) ?: "待估值"))
                            Text("待交割淨額 " + (assets.settlementsMinor?.let(::display) ?: "待確認"))
                            if (onNetWorth != null) TextButton(onClick = onNetWorth, modifier = Modifier.testTag("open-net-worth")) { Text("查看月底淨資產") }
                        }
                    }
                }
                if (debt.signum() < 0) Text("信用卡未繳為負數，代表溢繳餘額。", color = Muted, style = MaterialTheme.typography.labelSmall)
            }, onFailure = { Text("無法計算目前資金，請核對帳本", color = Coral) })
        }
    }
    if (showInfo) AlertDialog(onDismissRequest = { showInfo = false }, title = { Text("目前資金") }, text = {
        Text("存款與現金為銀行及現金帳戶的目前餘額，包含已封存帳戶，只計入截至今天的收付，不隨查看月份改變。\n\n今日淨資產以扣除卡債後的金額，加上券商現金、持股最新估值及待交割淨收付，合計後四捨五入至元。股票依成交日計入，交割前不重複計算現金。\n\n扣除卡債後為存款與現金減去信用卡未繳總額。信用卡未繳為負數時，代表溢繳餘額。")
    }, confirmButton = { TextButton(onClick = { showInfo = false }) { Text("知道了") } })
}
