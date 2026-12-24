@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.Account
import com.qbiexyz.mypocketfinance.core.AccountKind

/** Match the actual app window in split screen or after rotation. */
@Composable
internal fun pickerHeight(fraction: Float = .55f): androidx.compose.ui.unit.Dp {
    val pixels = LocalWindowInfo.current.containerSize.height
    return with(LocalDensity.current) { (pixels * fraction).toDp() }
}

@Composable
internal fun SelectionSheet(title: String, onDismiss: () -> Unit, cancelTag: String = "cancel-selection", content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Panel) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onDismiss, modifier = Modifier.testTag(cancelTag)) { Text("取消") }
            }
            content()
        }
    }
}

/** Transaction account selection only; other settings retain their existing choice controls. */
@Composable
internal fun AccountField(label: String, value: Account?, options: List<Account>, enabled: Boolean,
    onCreate: (() -> Unit)? = null, pickerOpen: MutableState<Boolean>? = null, onSelect: (Account) -> Unit) {
    val openState: MutableState<Boolean> = pickerOpen ?: rememberSaveable { mutableStateOf(false) }
    var open by openState
    val dismissInput = inputDismissAction()
    fun name(account: Account) = account.name + if (account.archived) "（已封存）" else if (account.kind == AccountKind.CREDIT) "（信用卡）" else ""
    Column {
        Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = { dismissInput(); if (options.isEmpty()) onCreate?.invoke() else open = true },
            enabled = enabled && (options.isNotEmpty() || onCreate != null),
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).semantics { contentDescription = label },
            shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
            Text(value?.let(::name) ?: if (options.isNotEmpty()) "請選擇" else if (onCreate != null) "＋ 新增帳戶" else "尚無可用項目", Modifier.weight(1f), maxLines = 2)
            Icon(Icons.Default.ExpandMore, null)
        }
    }
    if (open) SelectionSheet(label, { open = false }) {
        if (onCreate != null) TextButton(onClick = { open = false; onCreate() },
            enabled = enabled, modifier = Modifier.testTag("entry-create-account")) { Text("＋ 新增帳戶") }
        val scroll = rememberLazyListState(initialFirstVisibleItemIndex = options.indexOfFirst { it.id == value?.id }.coerceAtLeast(0))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = pickerHeight()).testTag("account-options"), state = scroll) {
            items(options, key = { it.id }) { account ->
                TextButton(onClick = { open = false; onSelect(account) }, enabled = enabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("account-option-${account.id}")) {
                    Text(name(account), Modifier.weight(1f))
                    if (account.id == value?.id) Icon(Icons.Default.Check, "目前帳戶", Modifier.size(20.dp))
                }
            }
        }
    }
}
