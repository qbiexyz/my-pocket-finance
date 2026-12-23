package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.Category

/** Browsing a major category is local to this panel; only a minor selection changes the form. */
@Composable
internal fun CategoryField(
    label: String,
    valueId: String?,
    categories: List<Category>,
    enabled: Boolean = true,
    recentCategories: List<Category> = emptyList(),
    onCreate: (() -> Unit)? = null,
    onSelect: (Category) -> Unit
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var browsingMajor by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = categories.find { it.id == valueId }
    val majors = categories.map { it.major }.distinct()
    val dismissInput = inputDismissAction()
    Column {
        Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(6.dp))
        OutlinedButton(
            onClick = {
                dismissInput()
                if (categories.isEmpty()) onCreate?.invoke()
                else { browsingMajor = selected?.major ?: majors.firstOrNull(); open = true }
            },
            enabled = enabled && (categories.isNotEmpty() || onCreate != null),
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).semantics { contentDescription = label },
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(
                selected?.let { "${it.major} / ${it.minor}" + if (it.archived) "（已封存）" else "" }
                    ?: if (categories.isNotEmpty()) "選擇大小分類" else if (onCreate != null) "＋ 新增分類" else "尚無可用分類",
                modifier = Modifier.weight(1f), maxLines = 2
            )
            Icon(Icons.Default.ExpandMore, null)
        }
    }
    if (open) {
        val activeMajor = browsingMajor?.takeIf { it in majors } ?: selected?.major ?: majors.firstOrNull()
        val majorScroll = rememberLazyListState(initialFirstVisibleItemIndex = majors.indexOf(activeMajor).coerceAtLeast(0))
        val minors = categories.filter { it.major == activeMajor }
        val minorScroll = rememberLazyListState()
        LaunchedEffect(activeMajor) {
            minorScroll.scrollToItem(minors.indexOfFirst { it.id == valueId }.takeIf { it >= 0 }?.plus(1) ?: 0)
        }
        SelectionSheet("選擇分類", { open = false }, "cancel-category-picker") {
            if (onCreate != null) TextButton(onClick = { open = false; onCreate() },
                enabled = enabled, modifier = Modifier.testTag("entry-create-category")) { Text("＋ 新增分類") }
            val recent = recentCategories.filter { !it.archived && categories.any { available -> available.id == it.id } }.distinctBy { it.id }.take(3)
            if (recent.isNotEmpty()) {
                Text("分類捷徑", color = Muted, style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("recent-categories")) {
                    items(recent, key = { it.id }) { category ->
                        AssistChip(onClick = { open = false; onSelect(category) }, enabled = enabled,
                            label = { Text("${category.major} / ${category.minor}") }, modifier = Modifier.testTag("recent-category-${category.id}"))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height((LocalConfiguration.current.screenHeightDp * 0.42f).dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LazyColumn(Modifier.weight(0.44f).testTag("picker-majors"), state = majorScroll, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(majors, key = { it }) { major ->
                        FilterChip(
                            selected = major == activeMajor,
                            onClick = { browsingMajor = major },
                            label = { Text(major) },
                            modifier = Modifier.fillMaxWidth().testTag("picker-major-$major")
                        )
                    }
                }
                LazyColumn(Modifier.weight(0.56f).testTag("picker-minors"), state = minorScroll, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item { Text(activeMajor.orEmpty(), fontWeight = FontWeight.SemiBold, color = Accent) }
                    items(minors, key = { it.id }) { category ->
                        TextButton(
                            onClick = { open = false; onSelect(category) }, enabled = enabled,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("picker-minor-${category.id}"),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) {
                            Text(category.minor + if (category.archived) "（已封存）" else "", Modifier.weight(1f))
                            if (category.id == valueId) Icon(Icons.Default.Check, "目前分類", Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}
