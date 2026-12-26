package com.qbiexyz.mypocketfinance.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.Account
import com.qbiexyz.mypocketfinance.core.Category
import com.qbiexyz.mypocketfinance.core.TransactionType

@Composable
internal fun EntryTypeSelector(
    type: TransactionType, busy: Boolean, split: Boolean, onSelect: (TransactionType) -> Unit
) {
    val types = remember { TransactionType.entries.filterNot { it == TransactionType.REFUND } }
    val haptic = rememberConfirmationFeedback()
    val pill = RoundedCornerShape(14.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().background(Panel, pill).padding(3.dp)) {
        val width = maxWidth / types.size
        val offset by animateDpAsState(width * types.indexOf(type).coerceAtLeast(0), tween(MOTION_MS), label = "entry-type")
        Box(Modifier.matchParentSize()) {
            Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(offset.roundToPx(), 0) }
                .width(width).fillMaxHeight().background(Accent.copy(alpha = .18f), pill))
        }
        Row(Modifier.fillMaxWidth().selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            types.forEach { option ->
                val active = type == option
                val enabled = !busy && (!split || option == TransactionType.EXPENSE)
                Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(pill).testTag("entry-type-${option.name}")
                    .selectable(selected = active, enabled = enabled, role = Role.RadioButton) {
                        if (!active) haptic()
                        onSelect(option)
                    }, contentAlignment = Alignment.Center) {
                    Text(typeLabel(option), style = MaterialTheme.typography.labelLarge,
                        color = when { !enabled -> Muted.copy(alpha = .55f); active -> Accent; else -> Muted })
                }
            }
        }
    }
}

/** The full fields and the sticky summary share the same draft and pickers. */
@Composable
internal fun EntrySelectionSummary(
    category: Category?, account: Account?, date: String, enabled: Boolean,
    onCategory: () -> Unit, onAccount: () -> Unit, onDate: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        EntrySummaryAction("category", "分類", category?.minor ?: "選分類", Icons.Default.Category,
            enabled, onCategory, Modifier.weight(1f), category?.let(::categoryName))
        EntrySummaryAction("account", "付款帳戶", account?.name ?: "選帳戶", Icons.Default.AccountBalanceWallet,
            enabled, onAccount, Modifier.weight(1.12f))
        EntrySummaryAction("date", "日期", date.takeLast(5).replace('-', '/'), Icons.Default.DateRange,
            enabled, onDate, Modifier.weight(.83f), date)
    }
}

@Composable
private fun EntrySummaryAction(
    tag: String, field: String, label: String, icon: ImageVector, enabled: Boolean,
    onClick: () -> Unit, modifier: Modifier, fullLabel: String? = null
) {
    val pulse = remember { Animatable(0f) }
    val value = fullLabel ?: label
    var previous by remember { mutableStateOf(value) }
    LaunchedEffect(value) {
        if (previous != value) {
            previous = value
            pulse.snapTo(.21f)
            pulse.animateTo(0f, tween(460))
        }
    }
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(12.dp),
        color = Accent.copy(alpha = .07f + pulse.value), contentColor = Accent,
        modifier = modifier.heightIn(min = 48.dp).testTag("entry-summary-$tag")
            .semantics { contentDescription = "更改$field，$value" }) {
        Row(Modifier.padding(horizontal = 6.dp), horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(16.dp))
            Spacer(Modifier.width(5.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun PreviousEntryFeedback(message: String?, enabled: Boolean, onEdit: (() -> Unit)? = null) {
    if (message == null) return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (LocalAmountsHidden.current) "已儲存上一筆" else message,
            Modifier.weight(1f).testTag("previous-entry-saved").semantics { liveRegion = LiveRegionMode.Polite },
            color = Mint, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (onEdit != null) TextButton(onClick = onEdit, enabled = enabled,
            modifier = Modifier.testTag("edit-previous-entry")) { Text("修改上一筆") }
    }
}
