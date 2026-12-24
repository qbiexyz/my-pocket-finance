package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import androidx.core.content.edit
import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A whole major follows new children; a refined major follows only the explicitly chosen category IDs. */
@Serializable
internal data class FilterShortcut(
    val type: TransactionType?, val query: String, val accounts: Set<String>,
    val wholeMajors: Set<String>, val minorIds: Set<String>,
    val amountMode: AmountMode, val first: String, val last: String
) {
    fun resolve(snapshot: LedgerSnapshot): TransactionFilter? {
        if (!snapshot.accounts.map { it.id }.containsAll(accounts)) return null
        val categories = snapshot.categories
        val selected = categories.filter { it.id in minorIds }
        if (selected.size != minorIds.size || !categories.map { it.major }.containsAll(wholeMajors)) return null
        val majors = wholeMajors + selected.map { it.major }
        val included = if (minorIds.isEmpty()) emptySet() else minorIds + categories.filter { it.major in wholeMajors }.map { it.id }
        return TransactionFilter(type = type, query = query, accountIds = accounts, majorCategories = majors,
            categoryIds = included, amount = TransactionAmount.parse(amountMode, first, last))
    }

    companion object {
        fun capture(snapshot: LedgerSnapshot, type: TransactionType?, query: String, accounts: List<String>,
                    majors: List<String>, excluded: List<String>, amount: TransactionAmount?): FilterShortcut {
            val children = snapshot.categories.filter { it.major in majors }
            val refined = children.filter { it.id in excluded }.mapTo(mutableSetOf()) { it.major }
            return FilterShortcut(type, query, accounts.toSet(), majors.toSet() - refined,
                children.filter { it.major in refined && it.id !in excluded }.mapTo(mutableSetOf()) { it.id },
                amount?.mode ?: AmountMode.ANY, amount?.first?.let(Ledger::formatAmount).orEmpty(),
                amount?.takeIf { it.mode == AmountMode.BETWEEN }?.last?.let(Ledger::formatAmount).orEmpty())
        }
    }
}

// Keep only labels of explicitly saved shortcuts. Free-form search text is never logged.
private fun recent(context: Context) = context.getSharedPreferences("recent_saved_filters", Context.MODE_PRIVATE)
private fun recentLabels(context: Context) = (0..2).mapNotNull { recent(context).getString(it.toString(), null) }
private fun rememberApplied(context: Context, label: String) {
    val names = (listOf(label) + recentLabels(context)).distinct().take(3)
    recent(context).edit {
        clear()
        names.forEachIndexed { index, name -> putString(index.toString(), name) }
    }
}

@Composable
internal fun RecentShortcuts(snapshot: LedgerSnapshot, onApply: (TransactionFilter) -> Unit) {
    val context = LocalContext.current
    val dismiss = inputDismissAction()
    val choices = remember(snapshot.accounts, snapshot.categories) {
        val prefs = context.getSharedPreferences("transaction_filter_shortcuts", Context.MODE_PRIVATE)
        recentLabels(context).mapNotNull { label ->
            runCatching {
                val raw = prefs.getString(label, null) ?: return@runCatching null
                Json.decodeFromString(FilterShortcut.serializer(), raw).resolve(snapshot)?.let { label to it }
            }.getOrNull()
        }
    }
    if (choices.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        item { Text("最近篩選", color = Muted, style = MaterialTheme.typography.labelMedium) }
        items(choices, key = { it.first }) { (name, filter) ->
            AssistChip(onClick = { rememberApplied(context, name); onApply(filter); dismiss() },
                label = { Text(name) }, modifier = Modifier.testTag("recent-filter-$name"))
        }
    }
}

@Composable
internal fun FilterShortcutsPage(snapshot: LedgerSnapshot, current: FilterShortcut, onApply: (TransactionFilter) -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("transaction_filter_shortcuts", Context.MODE_PRIVATE) }
    var entries by remember(prefs) { mutableStateOf(prefs.all) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> entries = prefs.all }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var naming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val active = current.type != null || current.query.isNotBlank() || current.accounts.isNotEmpty() ||
        current.wholeMajors.isNotEmpty() || current.minorIds.isNotEmpty() || current.amountMode != AmountMode.ANY
    Text("捷徑沿用交易頁目前的期間。", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = Muted,
        style = MaterialTheme.typography.bodySmall)
    DropdownMenuItem(text = { Text("儲存目前條件") }, leadingIcon = { Icon(Icons.Default.BookmarkAdd, null) },
        enabled = active, modifier = Modifier.testTag("save-filter-shortcut"), onClick = { naming = true })
    if (entries.isEmpty()) Text(if (active) "尚無常用篩選" else "請先選擇篩選條件或輸入搜尋文字。",
        Modifier.padding(16.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
    for ((label, raw) in entries.toSortedMap()) {
        val resolved = remember(raw, snapshot.accounts, snapshot.categories) {
            runCatching { Json.decodeFromString(FilterShortcut.serializer(), raw as String).resolve(snapshot) }.getOrNull()
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(enabled = resolved != null, role = Role.Button) { resolved?.let { rememberApplied(context, label); onApply(it) } }
                .testTag("apply-shortcut-$label").heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.Center) {
                Text(label)
                if (resolved == null) Text("條件已失效，請重新儲存。", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = { deleting = label }) { Icon(Icons.Default.DeleteOutline, "刪除捷徑 $label") }
        }
    }
    if (naming) {
        var input by rememberSaveable { mutableStateOf("") }
        val label = input.trim()
        val exists = label in entries
        AlertDialog(onDismissRequest = { naming = false }, title = { Text("儲存常用篩選") }, text = {
            OutlinedTextField(input, { input = it }, singleLine = true, label = { Text("捷徑名稱") },
                modifier = Modifier.fillMaxWidth().testTag("shortcut-name"), isError = exists,
                supportingText = if (exists) ({ Text("已有同名捷徑") }) else null)
        }, confirmButton = {
            TextButton(enabled = label.isNotEmpty() && !exists, onClick = {
                if (!prefs.contains(label)) prefs.edit { putString(label, Json.encodeToString(FilterShortcut.serializer(), current)) }
                naming = false
            }) { Text("儲存") }
        }, dismissButton = { TextButton(onClick = { naming = false }) { Text("取消") } })
    }
    deleting?.let { label ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("刪除「$label」捷徑？") },
            confirmButton = { TextButton(onClick = {
                prefs.edit { remove(label) }
                val history = recent(context)
                val key = (0..2).map { it.toString() }.firstOrNull { history.getString(it, null) == label }
                if (key != null) history.edit { remove(key) }
                deleting = null }) { Text("刪除") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } })
    }
}
