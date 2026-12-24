package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.qbiexyz.mypocketfinance.core.Favorite
import kotlin.math.abs

@Composable
internal fun FavoriteManager(items: List<Favorite>, busy: Boolean, onClose: () -> Unit, onNew: () -> Unit,
    onEdit: (Favorite) -> Unit, onDelete: (Favorite) -> Unit, onMove: (String, Int) -> Unit) {
    var sorting by rememberSaveable { mutableStateOf(false) }
    val format = moneyFormatter()
    val drag = remember(items, sorting, busy) { FavoriteDragState() }
    val move by rememberUpdatedState(onMove)
    val confirm = rememberConfirmationFeedback()
    EditorSheet("常用項目", onClose, actions = {
        TextButton(onClick = { sorting = !sorting }, enabled = !busy, modifier = Modifier.testTag("favorite-sort")) {
            Text(if (sorting) "完成" else "排序")
        }
    }) {
        Button(onClick = onNew, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("新增常用項目") }
        if (sorting && items.size > 1) Text("拖曳把手調整順序，也可以用上下箭頭。", color = Muted,
            style = MaterialTheme.typography.bodySmall)
        if (items.isEmpty()) EmptyState("還沒有常用項目", "可在記帳時勾選「同時存為常用項目」。", Icons.Default.BookmarkBorder)
        val destination = drag.destination()
        items.forEachIndexed { index, item ->
            key(item.id) {
                // Measure stable slots so the visual offsets never affect the drop target.
                val moving = drag.from == index
                val shift by animateFloatAsState(drag.shift(index, destination), tween(MOTION_MS), label = "favorite-slot")
                Box(Modifier.fillMaxWidth().onPlaced {
                    drag.measure(index, it.positionInParent().y, it.size.height)
                }.zIndex(if (moving) 1f else 0f)) {
                    Card(Modifier.fillMaxWidth().graphicsLayer {
                        translationY = when {
                            moving -> drag.distance
                            drag.from != null -> shift
                            else -> 0f
                        }
                    }.testTag("favorite-row-${item.id}")) {
                        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (sorting) Icon(Icons.Default.DragHandle, "拖曳排序 ${item.title}", tint = Accent,
                                modifier = Modifier.size(48.dp).testTag("favorite-drag-${item.id}")
                                    .pointerInput(drag, index) {
                                        if (busy || items.size < 2) return@pointerInput
                                        detectVerticalDragGestures(
                                            onDragStart = { drag.start(index) },
                                            onVerticalDrag = { change, delta -> change.consume(); drag.translate(delta) },
                                            onDragCancel = drag::cancel,
                                            onDragEnd = {
                                                val target = drag.destination()
                                                drag.cancel()
                                                if (target != null && target != index) {
                                                    confirm()
                                                    move(item.id, target - index)
                                                }
                                            }
                                        )
                                    }.padding(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.title, style = MaterialTheme.typography.titleMedium)
                                Text("${typeLabel(item.type)}${item.amountMinor?.let { " · NT$ ${format(it)}" } ?: " · 每次輸入金額"}",
                                    color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            if (sorting) {
                                IconButton(onClick = { onMove(item.id, -1) }, enabled = !busy && index > 0,
                                    modifier = Modifier.testTag("favorite-up-${item.id}")) { Icon(Icons.Default.KeyboardArrowUp, "上移 ${item.title}") }
                                IconButton(onClick = { onMove(item.id, 1) }, enabled = !busy && index < items.lastIndex,
                                    modifier = Modifier.testTag("favorite-down-${item.id}")) { Icon(Icons.Default.KeyboardArrowDown, "下移 ${item.title}") }
                            } else {
                                IconButton(onClick = { onEdit(item) }, enabled = !busy) { Icon(Icons.Default.Edit, "編輯 ${item.title}") }
                                IconButton(onClick = { onDelete(item) }, enabled = !busy) { Icon(Icons.Default.DeleteOutline, "刪除 ${item.title}") }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Only commit one move on release. Cancelling or replacing the list leaves the ledger untouched. */
private class FavoriteDragState {
    private val centers = mutableMapOf<Int, Float>()
    private val tops = mutableMapOf<Int, Float>()
    private val bottoms = mutableMapOf<Int, Float>()
    var from by mutableStateOf<Int?>(null)
        private set
    var distance by mutableFloatStateOf(0f)
        private set

    fun measure(index: Int, top: Float, height: Int) {
        tops[index] = top
        bottoms[index] = top + height
        centers[index] = top + height / 2f
    }

    fun start(index: Int) { from = index; distance = 0f }
    fun cancel() { from = null }

    fun translate(delta: Float) {
        val origin = centers[from ?: return] ?: return
        distance = (distance + delta).coerceIn(centers.values.min() - origin, centers.values.max() - origin)
    }

    fun destination(): Int? {
        val origin = centers[from ?: return null] ?: return null
        return centers.minByOrNull { abs(it.value - origin - distance) }?.key
    }

    fun shift(index: Int, destination: Int?): Float {
        val start = from ?: return 0f
        if (destination == null) return 0f
        return when {
            index > start && index <= destination -> (tops[start] ?: return 0f) - (tops[start + 1] ?: return 0f)
            index < start && index >= destination -> (bottoms[start] ?: return 0f) - (bottoms[start - 1] ?: return 0f)
            else -> 0f
        }
    }
}
