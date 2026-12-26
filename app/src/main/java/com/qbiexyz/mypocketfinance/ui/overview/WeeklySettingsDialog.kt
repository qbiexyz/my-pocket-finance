package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun WeeklySettingsDialog(
    enabled: Boolean, available: Boolean, denied: Boolean, change: (Boolean) -> Unit, request: () -> Unit, close: () -> Unit
) {
    AlertDialog(onDismissRequest = close, title = { Text("週報提醒") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("週日 22:00 · 台北時間", Modifier.weight(1f))
                    Switch(enabled, change, Modifier.testTag("weekly-switch"))
                }
                Text("點通知查看該週收支及接下來的待辦。手機通知不含金額，省電模式可能延遲送達。")
                if (enabled && !available) {
                    Text("目前無法傳送週報，請允許口袋帳本通知並開啟「每週財務回顧」頻道。", color = Caution)
                    TextButton(onClick = request, modifier = Modifier.testTag("weekly-permission")) {
                        Text(if (denied) "前往系統通知設定" else "開啟通知")
                    }
                }
                Text("固定收支沿用原通知設定。每日摘要與交割提醒只在 App 內顯示。", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }, confirmButton = { TextButton(onClick = close) { Text("完成") } })
}
