package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.Account
import com.qbiexyz.mypocketfinance.core.Category
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import com.qbiexyz.mypocketfinance.core.RecentCategories
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Large ledgers can be indexed while the amount field and keyboard open. Never show an old ledger's choices. */
@Composable
internal fun rememberEntrySuggestions(snapshot: LedgerSnapshot): RecentCategories.Index? {
    val result = remember(snapshot.transactions, snapshot.accounts, snapshot.categories) {
        mutableStateOf(if (snapshot.transactions.size <= 256) RecentCategories.index(snapshot) else null)
    }
    LaunchedEffect(result) {
        if (result.value == null) result.value = withContext(Dispatchers.Default) { RecentCategories.index(snapshot) }
    }
    return result.value
}

@Composable
internal fun ShortcutSearch(label: String, tag: String, value: String, onChange: (String) -> Unit) {
    val dismiss = inputDismissAction()
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { dismiss() }),
        modifier = Modifier.fillMaxWidth().testTag(tag))
}

@Composable
internal fun QuickNamesRow(
    names: List<String>, title: String, enabled: Boolean, preview: (String) -> String, onName: (String) -> Unit
) {
    if (names.isEmpty()) return
    var showAll by rememberSaveable { mutableStateOf(false) }
    val dismiss = inputDismissAction()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LazyRow(Modifier.weight(1f).testTag("entry-quick-names"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(names, key = { it }) { name ->
                FilterChip(selected = name == title, onClick = { onName(name) }, enabled = enabled,
                    label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.widthIn(max = 150.dp).semantics { contentDescription = "填入常用名稱 $name" })
            }
        }
        TextButton(onClick = { dismiss(); showAll = true }, enabled = enabled,
            contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.testTag("entry-all-names")) { Text("全部") }
    }
    if (showAll) SelectionSheet("常用名稱", { showAll = false }) {
        var query by rememberSaveable { mutableStateOf("") }
        if (names.size > 4) ShortcutSearch("搜尋常用名稱", "entry-name-search", query) { query = it }
        val found = names.filter { names.size <= 4 || it.contains(query.trim(), ignoreCase = true) }
        if (found.isEmpty()) Text("找不到相符名稱，請換個關鍵字。", color = Muted)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = pickerHeight())
            .testTag("entry-name-options")) {
            items(found, key = { it }) { name ->
                TextButton(onClick = { showAll = false; onName(name) }, enabled = enabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("entry-name-$name")) {
                    Column(Modifier.weight(1f)) {
                        Text(name)
                        Text(preview(name), style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    if (title == name) Text("目前名稱", color = Muted, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
internal fun CategoryShortcuts(recent: List<Category>, selectedId: String?, enabled: Boolean, onSelect: (Category) -> Unit) {
    if (recent.isEmpty()) return
    // Keep the best match visible after entering a different name, even if the last row was scrolled.
    androidx.compose.runtime.key(recent.first().id) {
        LazyRow(Modifier.fillMaxWidth().testTag("entry-quick-categories"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(recent, key = { it.id }) { category ->
                FilterChip(selectedId == category.id, { onSelect(category) }, enabled = enabled,
                    label = { Text("${category.major}／${category.minor}") },
                    modifier = Modifier.testTag("quick-category-${category.id}")
                        .semantics { contentDescription = "套用分類 ${category.major} ${category.minor}" })
            }
        }
    }
}

@Composable
internal fun RecentPaymentAccounts(recent: List<Account>, selectedId: String?, enabled: Boolean, onSelect: (Account) -> Unit) {
    if (recent.none { it.id != selectedId }) return
    LazyRow(Modifier.fillMaxWidth().testTag("entry-quick-accounts"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(recent, key = { it.id }) { account ->
            FilterChip(selectedId == account.id, { onSelect(account) }, enabled = enabled,
                label = { Text("用${account.name}") }, modifier = Modifier.testTag("quick-account-${account.id}")
                    .semantics { contentDescription = "選擇付款帳戶 ${account.name}" })
        }
    }
}

@Composable
internal fun EntryActions(busy: Boolean, favoriteOnly: Boolean, allowContinue: Boolean, nestedEdit: Boolean, onSave: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (allowContinue) {
            OutlinedButton(onClick = { onSave(true) }, enabled = !busy,
                modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("save-and-continue"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp), shape = shape) {
                Text("儲存再記")
            }
        }
        Button(onClick = { onSave(false) }, enabled = !busy,
            modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag(if (nestedEdit) "save-previous-entry" else "save-transaction"),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp), shape = shape) {
            Text(if (busy) "儲存中…" else if (favoriteOnly) "儲存常用項目" else if (nestedEdit) "更新上一筆" else "儲存交易")
        }
    }
}
