package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.Favorite

@Composable
internal fun FavoriteManager(items: List<Favorite>, busy: Boolean, onClose: () -> Unit, onNew: () -> Unit,
    onEdit: (Favorite) -> Unit, onDelete: (Favorite) -> Unit, onMove: (String, Int) -> Unit) {
    var sorting by rememberSaveable { mutableStateOf(false) }
    val format = moneyFormatter()
    EditorSheet("常用項目", onClose, actions = {
        TextButton(onClick = { sorting = !sorting }, enabled = !busy, modifier = Modifier.testTag("favorite-sort")) { Text(if (sorting) "完成" else "排序") }
    }) {
        Button(onClick = onNew, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("新增常用項目") }
        if (items.isEmpty()) EmptyState("還沒有常用項目", "可在記帳時勾選「同時存為常用項目」。", Icons.Default.BookmarkBorder)
        items.forEachIndexed { index, item ->
            Card(Modifier.fillMaxWidth().testTag("favorite-row-${item.id}")) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(item.title, style = MaterialTheme.typography.titleMedium)
                    Text("${typeLabel(item.type)}${item.amountMinor?.let { " · NT$ ${format(it)}" } ?: " · 每次輸入金額"}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.align(Alignment.End)) {
                        if (sorting) {
                            IconButton(onClick = { onMove(item.id, -1) }, enabled = !busy && index > 0, modifier = Modifier.testTag("favorite-up-${item.id}")) { Icon(Icons.Default.KeyboardArrowUp, "上移 ${item.title}") }
                            IconButton(onClick = { onMove(item.id, 1) }, enabled = !busy && index < items.lastIndex, modifier = Modifier.testTag("favorite-down-${item.id}")) { Icon(Icons.Default.KeyboardArrowDown, "下移 ${item.title}") }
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
