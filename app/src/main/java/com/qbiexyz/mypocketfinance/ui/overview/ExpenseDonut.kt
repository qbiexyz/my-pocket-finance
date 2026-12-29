package com.qbiexyz.mypocketfinance.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import kotlin.math.atan2
import kotlin.math.hypot

internal val ChartColors = listOf(Accent, Color(0xFFB5E0DA), Coral, Color(0xFFFFD784), Color(0xFFC9ACEE), Color(0xFF75C7D5))

@Composable
internal fun ExpenseDonut(snapshot: LedgerSnapshot, summary: MonthSummary, period: MonthRange, onTransactions: (String, String?, MonthRange) -> Unit) {
    val format = moneyFormatter()
    var major by rememberSaveable(period.start.toString(), period.end.toString()) { mutableStateOf<String?>(null) }
    var minor by rememberSaveable(major, period.start.toString(), period.end.toString()) { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable(major, period.start.toString(), period.end.toString()) { mutableStateOf(false) }
    val slices = remember(snapshot, summary, major) { OverviewReports.slices(snapshot, summary, major) }
    val total = slices.sumOf { it.amountMinor }
    val selected = slices.find { it.key == minor }
    val refunds = remember(snapshot, period) {
        if (summary.refundMinor == 0L) emptyMap() else OverviewReports.refundsByCategory(snapshot, period)
    }
    val refund = when {
        major == null -> summary.refundMinor
        selected != null -> refunds[selected.key] ?: 0L
        else -> snapshot.categories.filter { it.major == major }.sumOf { refunds[it.id] ?: 0L }
    }
    val gross = selected?.amountMinor ?: total
    LaunchedEffect(slices, minor) {
        if (selected == null) minor = null
        if (slices.isEmpty() && major != null) major = null
    }
    val colorSlots = remember(snapshot.categories, major) { ExpensePalette.slots(snapshot.categories, major, ChartColors.size) }
    val hasOther = slices.size > 6
    val chart = if (hasOther) slices.take(5) + ExpenseSlice("", "其他（${slices.size - 5} 類）", slices.drop(5).sumOf { it.amountMinor }) else slices
    val tailSelected = hasOther && selected != null && selected !in chart
    val visible = remember(colorSlots, chart) {
        ExpensePalette.visible(colorSlots, chart.map { it.key }.filter { it.isNotEmpty() }, ChartColors.size)
    }
    fun sliceColor(slice: ExpenseSlice): Color = visible[slice.key]?.let(ChartColors::get) ?: Muted
    val focus by animateFloatAsState(if (minor == null) 0f else 1f, tween(MOTION_MS), label = "slice emphasis")
    val reveal = remember(period, major) { androidx.compose.animation.core.Animatable(.9f) }
    LaunchedEffect(reveal) { reveal.animateTo(1f, tween(MOTION_MS)) }
    fun choose(index: Int) {
        if (hasOther && index == 5) {
            if (expanded && tailSelected) minor = null
            expanded = !expanded
        } else if (major == null) major = chart[index].key
        else minor = chart[index].key.takeUnless { it == minor }
    }
    Card(Modifier.fillMaxWidth().testTag("expense-breakdown"), colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (major != null) IconButton(onClick = { major = null }, modifier = Modifier.size(48.dp).testTag("expense-back")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回大分類") }
                Text(major ?: "支出去哪裡", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (major != null) TextButton(onClick = { onTransactions(requireNotNull(major), selected?.key, period) }, modifier = Modifier.testTag("expense-transactions")) { Text("查看交易") }
            }
            if (summary.refundMinor > 0) Text(
                "原始支出 ${format(gross)} · 退款 ${format(refund)} · 淨支出 ${format(gross - refund)}\n占比按原始支出計算",
                color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("expense-net"))
            if (total == 0L) Text("這段期間還沒有支出", color = Muted, modifier = Modifier.padding(vertical = 16.dp))
            else {
                val amount = format(gross)
                val amountBelow = LocalDensity.current.fontScale >= 1.3f || amount.length > 10
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.size(184.dp).testTag("expense-donut").semantics {
                        contentDescription = chart.joinToString("；") { "${it.label} ${format(it.amountMinor)}" }
                    }.pointerInput(chart, major) {
                        detectTapGestures { point ->
                            val dx = point.x - size.width / 2f; val dy = point.y - size.height / 2f
                            val radius = size.width / 2f
                            if (hypot(dx, dy) in radius * .65f..radius) {
                                val angle = ((Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())) + 450) % 360)
                                var boundary = 0.0
                                val index = chart.indexOfFirst { boundary += it.amountMinor.toDouble() / total * 360; angle < boundary }.coerceAtLeast(0)
                                choose(index)
                            }
                        }
                    }) {
                        val stroke = size.width * .14f
                        val inset = size.width * .09f
                        var startAngle = -90f
                        chart.forEachIndexed { index, slice ->
                            val sweep = (slice.amountMinor.toDouble() / total * 360).toFloat()
                            val selectedSlice = slice.key == minor || (slice.key.isEmpty() && tailSelected)
                            val width = stroke * reveal.value * if (selectedSlice) 1f + .22f * focus else 1f
                            drawArc(sliceColor(chart[index]), startAngle, sweep, false,
                                topLeft = Offset(inset, inset), size = Size(size.width - 2 * inset, size.height - 2 * inset),
                                alpha = if (selectedSlice) 1f else 1f - .48f * focus, style = Stroke(width))
                            startAngle += sweep
                        }
                    }
                    Column(Modifier.width(110.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(selected?.label ?: if (major == null) { if (summary.refundMinor > 0) "原始支出" else "期間支出" } else "分類支出", color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                        if (!amountBelow) AmountText(amount, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
                if (amountBelow) AmountText(amount, Modifier.align(Alignment.CenterHorizontally).testTag("donut-amount"), color = MaterialTheme.colorScheme.onSurface)
                chart.forEachIndexed { index, slice ->
                    ExpenseLegend(slice, total, sliceColor(chart[index]), slice.key == minor,
                        if (hasOther && index == 5) "expense-other" else "expense-slice-${slice.key}",
                        disclosure = if (slice.key.isEmpty()) expanded else null) { choose(index) }
                }
                if (hasOther && expanded) Column(Modifier.fillMaxWidth().padding(start = 16.dp)
                    .background(Muted.copy(alpha = .06f), RoundedCornerShape(10.dp)).padding(horizontal = 6.dp)) {
                    slices.drop(5).forEach { slice ->
                        ExpenseLegend(slice, total, Muted, slice.key == minor, "expense-slice-${slice.key}") {
                            if (major == null) major = slice.key else minor = slice.key.takeUnless { it == minor }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpenseLegend(slice: ExpenseSlice, total: Long, color: Color, selected: Boolean, tag: String, disclosure: Boolean? = null, onClick: () -> Unit) {
    val format = moneyFormatter()
    val tint by animateColorAsState(if (selected) Accent.copy(alpha = .13f) else Color.Transparent, tween(MOTION_MS), label = "category")
    val percent = java.lang.String.format(java.util.Locale.TAIWAN, "%.1f%%", slice.amountMinor.toDouble() / total * 100)
    val amount = format(slice.amountMinor)
    // The marker stays with the label, even if the numbers wrap onto a second line.
    @Composable fun Label(modifier: Modifier) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.size(9.dp).background(color, CircleShape).testTag("$tag-dot"))
            Text(slice.label, Modifier.testTag("$tag-name"), style = MaterialTheme.typography.bodyMedium)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().testTag(tag).clickable(onClick = onClick)
        .background(tint, RoundedCornerShape(8.dp)).padding(horizontal = 4.dp)) {
        val stacked = maxWidth < 244.dp || LocalDensity.current.fontScale >= 1.3f || amount.length > 11 || slice.label.length > 6
        val detail: @Composable RowScope.() -> Unit = {
            AmountText(amount, Modifier.weight(1f).wrapContentWidth(Alignment.End),
                color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
            Text(percent, Modifier.widthIn(min = 46.dp), color = Muted, textAlign = androidx.compose.ui.text.style.TextAlign.End,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
            if (disclosure != null) DisclosureArrow(disclosure, if (disclosure) "收合其他分類" else "展開其他分類")
            else Icon(Icons.Default.ChevronRight, null, tint = Muted, modifier = Modifier.size(16.dp))
        }
        val gap = Arrangement.spacedBy(8.dp)
        if (stacked) Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).heightIn(min = 48.dp)) {
            Label(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically, content = detail)
        } else Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
            Label(Modifier.weight(1.12f))
            detail()
        }
    }
}
