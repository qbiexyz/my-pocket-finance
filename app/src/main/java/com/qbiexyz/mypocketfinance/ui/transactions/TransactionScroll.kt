package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.flow.collect

/** React to deliberate scroll gestures, not re-layout after filtering or saving. */
@Composable
internal fun Modifier.transactionScroll(listState: LazyListState, onExpanded: (Boolean) -> Unit): Modifier {
    val update by rememberUpdatedState(onExpanded)
    val threshold = with(LocalDensity.current) { 16.dp.toPx() }
    val connection = remember(threshold) {
        object : NestedScrollConnection {
            var distance = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && consumed.y != 0f) {
                    if (distance.sign != consumed.y.sign) distance = 0f
                    distance += consumed.y
                    if (abs(distance) >= threshold) { update(distance > 0); distance = 0f }
                }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(listState) {
        update(true)
        snapshotFlow { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 }
            .collect { atTop -> if (atTop) update(true) }
    }
    return nestedScroll(connection)
}
