package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.Category
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import java.util.UUID

private data class PendingMajorRename(val original: String, val target: String, val categoryIds: Set<String>)

@Composable
internal fun CategoryEditorDialog(
    snapshot: LedgerSnapshot, busy: Boolean, feedback: String?, close: () -> Unit,
    editingId: String = "new", initialMajor: String = "", onSave: (Category) -> Unit
) {
    val original = snapshot.categories.find { it.id == editingId }
    val id = rememberSaveable { if (editingId == "new") UUID.randomUUID().toString() else editingId }
    var major by rememberSaveable { mutableStateOf(initialMajor) }
    var minor by rememberSaveable { mutableStateOf(original?.minor.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(if (editingId == "new") "新增分類" else "編輯小分類") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val existingMajors = snapshot.categories.map { it.major }.distinct()
                if (existingMajors.isNotEmpty()) ChoiceField("沿用大分類", major.takeIf { it in existingMajors }, existingMajors, { it }, { major = it }, !busy, "或在下方建立新大分類")
                OutlinedTextField(major, { major = it }, label = { Text("大分類名稱") }, singleLine = true, enabled = !busy)
                if (editingId != "new") Text("更改此處只會移動這個小分類；整組改名請使用大分類選項。", color = Muted, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(minor, { minor = it }, label = { Text("小分類名稱") }, singleLine = true, enabled = !busy)
                error?.let { Text(it, color = Coral) }
                feedback?.let { Text(it, color = Coral) }
            }
        },
        confirmButton = { Button(enabled = !busy, onClick = {
            when {
                major.isBlank() || minor.isBlank() -> error = "大分類與小分類都需要名稱。"
                snapshot.categories.any { it.id != editingId && it.major == major.trim() && it.minor == minor.trim() } -> error = "這個大小分類組合已存在。"
                else -> {
                    val item = Category(id, major.trim(), minor.trim(), original?.archived ?: false)
                    if (snapshot.categories.any { it == item }) close()
                    else onSave(item)
                }
            }
        }) { Text("儲存") } },
        dismissButton = { TextButton(onClick = { close() }, enabled = !busy) { Text("取消") } }
    )
}

@Composable
internal fun CategoryManager(
    snapshot: LedgerSnapshot,
    busy: Boolean,
    feedback: String?,
    onClose: () -> Unit,
    onSave: (Category) -> Unit,
    onRenameMajor: (String, String) -> Unit
) {
    var expandedMajors by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var major by rememberSaveable { mutableStateOf("") }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    var renamingMajor by rememberSaveable { mutableStateOf<String?>(null) }
    var newMajorName by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingSave by remember { mutableStateOf<Category?>(null) }
    var pendingRename by remember { mutableStateOf<PendingMajorRename?>(null) }
    var archiveConfirm by remember { mutableStateOf<Category?>(null) }

    fun startEditing(category: Category?, group: String = "") {
        editingId = category?.id ?: "new"
        major = category?.major ?: group
        error = null
    }

    LaunchedEffect(snapshot.categories) {
        pendingSave?.let { item ->
            if (snapshot.categories.any { it == item }) {
                expandedMajors = (expandedMajors + item.major).distinct()
                pendingSave = null
                editingId = null
                archiveConfirm = null
            }
        }
        pendingRename?.let { pending ->
            if (pending.categoryIds.all { id -> snapshot.categories.any { it.id == id && it.major == pending.target } } &&
                snapshot.categories.none { it.major == pending.original }) {
                expandedMajors = (expandedMajors.filterNot { it == pending.original } + pending.target).distinct()
                pendingRename = null
                renamingMajor = null
            }
        }
    }

    EditorSheet("大小分類", { if (!busy) onClose() }) {
        Text("點大分類展開小分類。整組改名會同步更新歷史顯示；封存會保留歷史資料。", color = Muted, style = MaterialTheme.typography.bodySmall)
        Button(onClick = { startEditing(null) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Add, null)
            Spacer(Modifier.width(8.dp))
            Text("新增分類")
        }
        if (snapshot.categories.isEmpty()) EmptyState("還沒有分類", "先新增大分類與小分類，之後就能記錄支出。", Icons.Default.Category)
        val visibleGroups = snapshot.categories.filter { showArchived || !it.archived }.groupBy { it.major }
        visibleGroups.forEach { (group, categories) ->
            val expanded = group in expandedMajors
            var menuOpen by remember(group) { mutableStateOf(false) }
            Card(modifier = Modifier.fillMaxWidth().testTag("category-group-$group"), colors = CardDefaults.cardColors(containerColor = Panel)) {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).clickable(enabled = !busy) {
                            expandedMajors = if (expanded) expandedMajors - group else expandedMajors + group
                        }.padding(horizontal = 12.dp, vertical = 16.dp).testTag("category-group-toggle-$group"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(group, fontWeight = FontWeight.SemiBold)
                            Text("${categories.size} 個小分類", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (expanded) "收合 $group" else "展開 $group", tint = Muted)
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }, enabled = !busy) { Icon(Icons.Default.MoreVert, "大分類選項 $group", tint = Muted) }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text("整組改名") }, onClick = { menuOpen = false; renamingMajor = group; newMajorName = group; error = null })
                            DropdownMenuItem(text = { Text("新增小分類") }, onClick = { menuOpen = false; startEditing(null, group) })
                        }
                    }
                }
                if (expanded) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.surfaceVariant)
                    categories.forEach { category ->
                        CategoryManagementRow(category, busy, onEdit = { startEditing(category) }, onArchive = { archiveConfirm = category; error = null })
                    }
                    TextButton(onClick = { startEditing(null, group) }, enabled = !busy, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                        Icon(Icons.Default.Add, null)
                        Spacer(Modifier.width(6.dp))
                        Text("新增小分類")
                    }
                }
            }
        }
        if (snapshot.categories.any { it.archived }) Row(Modifier.clickable(enabled = !busy) { showArchived = !showArchived }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(showArchived, { showArchived = it }, enabled = !busy)
            Text("顯示已封存分類")
        }
        feedback?.let { Text(it, color = Coral, style = MaterialTheme.typography.bodySmall) }
    }

    editingId?.let { id ->
        CategoryEditorDialog(snapshot, busy, feedback, { editingId = null }, id, major) { item ->
            pendingSave = item
            onSave(item)
        }
    }

    renamingMajor?.let { original ->
        AlertDialog(
            onDismissRequest = { if (!busy) renamingMajor = null },
            title = { Text("大分類整組改名") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("旗下 ${snapshot.categories.count { it.major == original }} 個小分類（含已封存）將一起移到新名稱，歷史交易會同步顯示。", style = MaterialTheme.typography.bodySmall, color = Muted)
                    OutlinedTextField(newMajorName, { newMajorName = it }, label = { Text("新的大分類名稱") }, singleLine = true, enabled = !busy)
                    error?.let { Text(it, color = Coral) }
                    feedback?.let { Text(it, color = Coral) }
                }
            },
            confirmButton = { Button(enabled = !busy, onClick = {
                val target = newMajorName.trim()
                when {
                    target.isEmpty() -> error = "請輸入大分類名稱。"
                    target == original -> renamingMajor = null
                    snapshot.categories.any { it.major == target } -> error = "這個大分類名稱已存在，請使用其他名稱。"
                    else -> {
                        pendingRename = PendingMajorRename(original, target, snapshot.categories.filter { it.major == original }.map { it.id }.toSet())
                        onRenameMajor(original, target)
                    }
                }
            }) { Text("儲存名稱") } },
            dismissButton = { TextButton(onClick = { renamingMajor = null }, enabled = !busy) { Text("取消") } }
        )
    }

    archiveConfirm?.let { category ->
        AlertDialog(
            onDismissRequest = { if (!busy) archiveConfirm = null },
            title = { Text(if (category.archived) "重新啟用分類？" else "封存分類？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (category.archived) "「${categoryName(category)}」將重新出現在記帳選單。" else "「${categoryName(category)}」會從新增交易選單隱藏；歷史交易與報表保留。")
                    feedback?.let { Text(it, color = Coral) }
                }
            },
            confirmButton = { TextButton(onClick = { val item = category.copy(archived = !category.archived); pendingSave = item; onSave(item) }, enabled = !busy) { Text("確認") } },
            dismissButton = { TextButton(onClick = { archiveConfirm = null }, enabled = !busy) { Text("取消") } }
        )
    }
}

@Composable
private fun CategoryManagementRow(category: Category, busy: Boolean, onEdit: () -> Unit, onArchive: () -> Unit) {
    var menuOpen by remember(category.id) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp).testTag("category-row-${category.id}"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable(enabled = !busy, onClick = onEdit).padding(vertical = 14.dp)) {
            Text(category.minor, fontWeight = FontWeight.Medium)
            if (category.archived) Text("已封存", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Box {
            IconButton(onClick = { menuOpen = true }, enabled = !busy) { Icon(Icons.Default.MoreVert, "小分類選項 ${category.minor}", tint = Muted) }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("編輯／移動") }, onClick = { menuOpen = false; onEdit() })
                DropdownMenuItem(text = { Text(if (category.archived) "重新啟用" else "封存") }, onClick = { menuOpen = false; onArchive() })
            }
        }
    }
}
