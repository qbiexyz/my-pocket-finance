package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.ImportPreview
import com.qbiexyz.mypocketfinance.core.Transaction

@Composable
internal fun TrashConfirmation(
    tx: Transaction, busy: Boolean, message: String?, cancel: () -> Unit, confirm: () -> Unit
) {
    val format = moneyFormatter()
    AlertDialog(
        onDismissRequest = { if (!busy) cancel() }, title = { Text("移至垃圾桶？") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${tx.date}・${tx.title}\nNT$ ${format(tx.amountMinor)}\n\n${if (tx.splits.isNotEmpty()) "整筆交易與 ${tx.splits.size} 筆拆分會一起移入垃圾桶。\n" else ""}原消費若有退款，會連同退款整組移入垃圾桶，並可整組復原。可在 30 天內還原，期限到後會永久移除。帳戶餘額與報表會一併更新。")
            message?.let { Text(it, color = Coral) }
        } },
        confirmButton = { TextButton(onClick = confirm, enabled = !busy, modifier = Modifier.testTag("confirm-trash-delete")) { Text("移至垃圾桶", color = Coral) } },
        dismissButton = { TextButton(onClick = cancel, enabled = !busy) { Text("保留") } }
    )
}

@Composable
internal fun LedgerImportConfirmation(
    preview: ImportPreview, busy: Boolean, message: String?, cancel: () -> Unit, confirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!busy) cancel() },
        title = { Text(if (preview.isRestore) "確認還原帳本" else "確認匯入帳本") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                preview.comparison?.let {
                    Text(it, color = Caution, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("restore-comparison"))
                    HorizontalDivider()
                    Text("還原會帶入常用名稱。付款與交割帳戶偏好、名稱對應規則沿用這支手機的設定，還原後可點「檢查偏好」。", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
                Text(if (LocalAmountsHidden.current) preview.maskedSummary else preview.summary)
                message?.let { Text(it, color = Coral) }
                if (preview.isRestore) Text("確認後，這份備份將取代目前的全部帳本、規劃與對帳資料。App 會先保留目前帳本的安全副本。", color = Coral)
                else Text("原始 Google Sheet 會保留。匯入後請再核對筆數、金額、分類、餘額與卡債。", color = Muted)
            }
        },
        confirmButton = { Button(onClick = confirm, enabled = !busy) { Text(if (preview.isRestore) "確認替換帳本" else "確認匯入") } },
        dismissButton = { TextButton(onClick = cancel, enabled = !busy) { Text("取消") } }
    )
}
