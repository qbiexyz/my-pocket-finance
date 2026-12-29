package com.qbiexyz.mypocketfinance.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import java.time.YearMonth
import kotlin.math.abs

internal const val MOTION_MS = 160

/** Only the incoming page moves. A second tap never has to wait for an outgoing tree. */
@Composable
internal fun Modifier.financePageMotion(page: Int): Modifier {
    val transition = remember { androidx.compose.animation.core.Animatable(1f) }
    val previous = remember { mutableIntStateOf(page) }
    LaunchedEffect(page) {
        if (page != previous.intValue) {
            val direction = if (page > previous.intValue) 1f else -1f
            previous.intValue = page
            transition.snapTo(1f - direction)
            transition.animateTo(1f, tween(MOTION_MS))
        }
    }
    return graphicsLayer {
        val offset = 1f - transition.value
        translationX = 8.dp.toPx() * offset
        alpha = 1f - .12f * abs(offset)
    }
}

@Composable
internal fun DisclosureArrow(expanded: Boolean, label: String? = null) {
    val angle by animateFloatAsState(if (expanded) 180f else 0f, tween(MOTION_MS), label = "disclosure")
    Icon(Icons.Default.ExpandMore, label, Modifier.rotate(angle), tint = Muted)
}

@Composable
internal fun rememberConfirmationFeedback(): () -> Unit {
    val view = LocalView.current
    // Let Android apply the user's touch feedback and device settings.
    return remember(view) { { view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK); Unit } }
}

/** Only consume a deliberate horizontal gesture on a control that also has tap actions. */
@Composable
internal fun Modifier.horizontalAction(enabled: Boolean = true, action: (Int) -> Unit): Modifier {
    val latest by rememberUpdatedState(action)
    if (!enabled) return this
    return pointerInput(Unit) {
        var delta = 0f
        val threshold = 48.dp.toPx()
        detectHorizontalDragGestures(
            onDragStart = { delta = 0f },
            onDragCancel = { delta = 0f },
            onDragEnd = { if (abs(delta) >= threshold) latest(if (delta < 0f) 1 else -1) }
        ) { change, distance -> change.consume(); delta += distance }
    }
}

@Composable
internal fun MonthLabel(month: YearMonth) {
    AnimatedContent(month, transitionSpec = {
        val direction = if (targetState > initialState) 1 else -1
        (slideInHorizontally(tween(MOTION_MS)) { it * direction / 3 } + fadeIn(tween(MOTION_MS))) togetherWith
            (slideOutHorizontally(tween(MOTION_MS)) { -it * direction / 3 } + fadeOut(tween(100)))
    }, label = "selected month") { value ->
        Text("${value.year} 年 ${value.monthValue} 月", style = MaterialTheme.typography.titleMedium)
    }
}

internal fun moveMonth(month: YearMonth, direction: Int, change: (YearMonth) -> Unit) {
    val next = month.plusMonths(direction.toLong())
    if (next.year in 1..9999) change(next)
}
