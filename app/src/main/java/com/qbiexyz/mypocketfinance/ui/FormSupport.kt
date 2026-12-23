package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.Ledger

/** Compare saved amounts rather than harmless differences such as 10 and 10.00. */
internal fun canonicalAmount(value: String): String =
    runCatching { Ledger.parseAmount(value).toString() }.getOrElse { value.trim() }

@Composable
internal fun FieldErrorText(message: String?, tag: String) {
    if (message != null) Text(message, Modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite },
        color = Coral, style = MaterialTheme.typography.bodySmall)
}

/** The editor's close button and Dialog back callback share this guard. */
@Composable
internal fun rememberFormClose(dirty: Boolean, busy: Boolean, onClose: () -> Unit): () -> Unit {
    var confirming by remember { mutableStateOf(false) }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirming = false },
            title = { Text("尚未儲存") },
            text = { Text("內容已變更，離開會放棄本次編輯。") },
            confirmButton = { TextButton(onClick = { confirming = false }, enabled = !busy) { Text("繼續編輯") } },
            dismissButton = { TextButton(onClick = { confirming = false; onClose() }, enabled = !busy) { Text("放棄離開", color = Coral) } }
        )
    }
    return { if (!busy) { if (dirty) confirming = true else onClose() } }
}

/** Lives in EditorSheet.footer, outside the scrolling form and above the keyboard. */
@Composable
internal fun FormFooter(
    busy: Boolean, error: String?, feedback: String?, label: String, tag: String,
    onSave: () -> Unit, saveEnabled: Boolean = true, leading: (@Composable RowScope.() -> Unit)? = null
) {
    val dismissInput = inputDismissAction()
    Surface(color = Ink) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PlanningErrors(error, feedback)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                leading?.invoke(this)
                Button(onClick = { dismissInput(); onSave() }, enabled = !busy && saveEnabled,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(tag)) {
                    Text(if (busy) "處理中…" else label)
                }
            }
        }
    }
}
