@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.qbiexyz.mypocketfinance.core.*
import java.time.LocalDate
import java.time.ZoneId

internal fun today() = LocalDate.now(ZoneId.of("Asia/Taipei"))
internal fun typeLabel(type: TransactionType) = when (type) {
    TransactionType.INCOME -> "收入"
    TransactionType.EXPENSE -> "支出"
    TransactionType.TRANSFER -> "轉帳"
    TransactionType.REPAYMENT -> "繳卡費"
    TransactionType.REFUND -> "退款"
}
internal fun kindLabel(kind: AccountKind) = when (kind) {
    AccountKind.CASH -> "現金"
    AccountKind.BANK -> "銀行"
    AccountKind.CREDIT -> "信用卡"
}
internal fun money(minor: Long) = TwdDisplay.amount(minor)
internal fun money(minor: java.math.BigInteger) = TwdDisplay.amount(minor)
internal fun averageTwd(minor: Long, days: Int) = TwdDisplay.average(minor, days)
internal fun estimatedTwd(minor: java.math.BigInteger) = money(minor)

// Prices, original currencies and exact editor previews keep their fractional precision.
internal fun exactMoney(minor: Long) = formatMoney(java.math.BigDecimal.valueOf(minor, 2))
internal fun exactMoney(minor: java.math.BigInteger) = formatMoney(java.math.BigDecimal(minor, 2))
private fun formatMoney(amount: java.math.BigDecimal) =
    java.text.NumberFormat.getNumberInstance(java.util.Locale.TAIWAN).apply { maximumFractionDigits = 2 }.format(amount)
internal fun categoryName(category: Category?) = category?.let { "${it.major} · ${it.minor}" } ?: "未分類"

@Composable
internal fun PageHeading(title: String, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        action?.invoke()
    }
}

@Composable
internal fun MoneyStat(label: String, amount: Long, modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = Paper, drillDown: Boolean = false) {
    val format = moneyFormatter()
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
            if (drillDown) Icon(Icons.Default.ChevronRight, null, Modifier.size(18.dp), tint = Accent)
        }
        Spacer(Modifier.height(4.dp))
        AmountText(format(amount), color = color, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
internal fun SectionTitle(title: String, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        action?.invoke()
    }
}

@Composable
internal fun ExpandableDetails(label: String, tag: String, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.animateContentSize(tween(MOTION_MS))) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .testTag(tag).semantics { stateDescription = if (expanded) "已展開" else "已收合" },
            contentPadding = PaddingValues(horizontal = 0.dp)) {
            Text(label, Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.labelMedium)
            DisclosureArrow(expanded)
        }
        if (expanded) content()
    }
}

@Composable
internal fun EmptyState(title: String, description: String, icon: ImageVector) {
    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, Modifier.size(32.dp), tint = Muted)
        Text(title, fontWeight = FontWeight.Medium)
        Text(description, color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun EditorSheet(title: String, onClose: () -> Unit, closeEnabled: Boolean = true, footer: (@Composable () -> Unit)? = null, actions: (@Composable RowScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = { if (closeEnabled) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = Ink) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose, enabled = closeEnabled) { Icon(Icons.Default.Close, "關閉") }
                    Text(title, Modifier.weight(1f).padding(start = 6.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    actions?.invoke(this)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
                footer?.invoke()
            }
        }
    }
}

@Composable
internal fun <T> ChoiceField(label: String, value: T?, options: List<T>, optionLabel: (T) -> String, onSelect: (T) -> Unit, enabled: Boolean = true, placeholder: String = "請選擇") {
    var expanded by remember { mutableStateOf(false) }
    val dismissInput = inputDismissAction()
    Column {
        Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(6.dp))
        Box {
            OutlinedButton(onClick = { dismissInput(); expanded = true }, enabled = enabled && options.isNotEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).semantics { contentDescription = label }, shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                Text(value?.let(optionLabel) ?: if (options.isEmpty()) "尚無可用項目" else placeholder, modifier = Modifier.weight(1f), maxLines = 2)
                Icon(Icons.Default.ExpandMore, null)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 320.dp)) {
                options.forEach { option ->
                    DropdownMenuItem(text = { Text(optionLabel(option)) }, onClick = { onSelect(option); expanded = false })
                }
            }
        }
    }
}

/** Read these locals inside the editor Dialog so its text fields lose focus before a popup opens. */
@Composable
internal fun inputDismissAction(): () -> Unit {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    return { focusManager.clearFocus(force = true); keyboard?.hide() }
}
