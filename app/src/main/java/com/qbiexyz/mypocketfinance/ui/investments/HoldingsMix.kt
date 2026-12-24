package com.qbiexyz.mypocketfinance.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.Portfolio
import java.math.RoundingMode

private fun percent(value: Long, total: Long) = value.toBigDecimal().movePointRight(2)
    .divide(total.toBigDecimal(), 1, RoundingMode.HALF_UP)

@Composable
internal fun HoldingsMix(portfolio: Portfolio) {
    val holdings = remember(portfolio) { portfolio.positions.filter { it.shares > 0 }.sortedBy { it.symbol } }
    if (holdings.isEmpty()) return
    if (LocalAmountsHidden.current) {
        Text("持股比重已隱藏", color = Muted, style = MaterialTheme.typography.labelMedium)
        return
    }
    val total = portfolio.securitiesValueMinor
    val taiwanValue = if (total != null && total > 0L) {
        holdings.filter { it.us == null }.sumOf { requireNotNull(it.marketValueMinor) }
    } else null
    val summary = when {
        total == null -> "${holdings.count { it.marketValueMinor == null }} 檔待估值"
        taiwanValue == null -> "持股市值為零"
        else -> {
            val taiwan = percent(taiwanValue, total)
            val us = 100.toBigDecimal() - taiwan
            "台股 ${taiwan.stripTrailingZeros().toPlainString()}%　美股 ${us.stripTrailingZeros().toPlainString()}%"
        }
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val angle by animateFloatAsState(if (expanded) 180f else 0f, tween(160), label = "持股比重")
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
        .semantics { stateDescription = if (expanded) "已展開" else "已收合" }
        .testTag("investment-mix").heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("持股比重", Modifier.weight(1f), color = Paper, style = MaterialTheme.typography.labelLarge)
            Icon(Icons.Default.ExpandMore, null, modifier = Modifier.rotate(angle), tint = Muted)
        }
        Text(summary, color = Muted, style = MaterialTheme.typography.bodySmall)
        if (total != null && taiwanValue != null) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp).height(6.dp).clip(RoundedCornerShape(4.dp))) {
                if (taiwanValue > 0) Spacer(Modifier.fillMaxHeight().weight(taiwanValue.toFloat()).background(Accent))
                if (total > taiwanValue) Spacer(Modifier.fillMaxHeight().weight((total - taiwanValue).toFloat()).background(ChartColors[1]))
            }
        }
    }
    Column(Modifier.fillMaxWidth().animateContentSize(tween(180)), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (expanded) holdings.forEach { position ->
            val us = position.us
            val value = position.marketValueMinor
            val ratio = when {
                value == null && us != null && us.usdTwdRate == null -> "待匯率"
                value == null -> "待估值"
                total == null || total == 0L -> "—"
                else -> "${percent(value, total).stripTrailingZeros().toPlainString()}%"
            }
            Row(Modifier.fillMaxWidth().testTag("investment-weight-${position.symbol}")) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    val label = listOf(position.symbol, position.name).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                    Text(label, color = Paper, style = MaterialTheme.typography.bodyMedium)
                    val dates = listOfNotNull(position.priceDate?.let { "估值 $it" }, us?.rateDate?.let { "匯率 $it" })
                    if (dates.isNotEmpty()) Text(dates.joinToString(" · "), color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                Text(ratio, color = Paper, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
