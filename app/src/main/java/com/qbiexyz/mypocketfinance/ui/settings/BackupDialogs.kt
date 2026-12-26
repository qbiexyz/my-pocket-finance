package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.BuildConfig

private val publicClientId = Regex("[a-zA-Z0-9_-]{1,256}")

@Composable
internal fun PCloudConnectionDialog(
    publicClientConfigured: Boolean, previousId: String?, previousFolder: String?,
    onDismiss: () -> Unit, onConnect: (String, String) -> Unit
) {
    var custom by remember {
        mutableStateOf(!publicClientConfigured || !previousFolder.isNullOrBlank() ||
            (!previousId.isNullOrBlank() && previousId != BuildConfig.PCLOUD_CLIENT_ID))
    }
    var id by remember { mutableStateOf(previousId.orEmpty()) }
    var directory by remember { mutableStateOf(previousFolder.orEmpty()) }
    var consent by remember { mutableStateOf(false) }
    val folder = if (custom) directory.trim() else ""
    val client = if (custom) id.trim() else ""
    val invalidFolder = folder == "." || folder == ".." || folder.length > 128 ||
        folder.any { it == '/' || it == '\\' || it.isISOControl() }
    val invalidClient = custom && !publicClientId.matches(client)
    val switching = !previousId.isNullOrBlank() &&
        (previousId != client.ifBlank { BuildConfig.PCLOUD_CLIENT_ID } || previousFolder.orEmpty() != folder)
    EditorSheet("連線 pCloud", onDismiss, footer = {
        Button(
            onClick = { onConnect(client, folder) },
            enabled = consent && !invalidFolder && !invalidClient,
            modifier = Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 48.dp).testTag("oauth-authorize")
        ) { Text("前往瀏覽器授權") }
    }) {
        Text("請在 pCloud 網頁確認帳號與授權範圍。連線後可以先預覽雲端帳本。")
        if (switching) Text("切換應用程式或資料夾不會搬移舊檔。連線後請確認位置，再開啟每日檢查。",
            color = Caution, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("oauth-switch-warning"))
        if (publicClientConfigured) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("oauth-custom")
                .toggleable(custom, role = Role.Switch, onValueChange = { custom = it; consent = false }),
                verticalAlignment = Alignment.CenterVertically) {
                Text("進階 · 自訂應用程式", Modifier.weight(1f))
                Switch(checked = custom, onCheckedChange = null)
            }
        }
        if (custom) {
            if (!publicClientConfigured) Text("此版本未內建 pCloud 授權設定。請填入已註冊的公開 Client ID。",
                color = Accent, style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(id, { id = it; consent = false }, singleLine = true,
                label = { Text("公開 Client ID") },
                supportingText = { Text(if (id.isNotBlank() && invalidClient) "請確認 Client ID，只接受英數、底線與連字號"
                    else "請勿輸入密碼、Client Secret 或存取權杖") },
                isError = id.isNotBlank() && invalidClient, modifier = Modifier.fillMaxWidth().testTag("oauth-client-id"))
            OutlinedTextField(directory, { directory = it; consent = false }, singleLine = true,
                label = { Text("子資料夾（選填）") },
                supportingText = { Text(if (invalidFolder) "限一層資料夾名稱，最多 128 字" else "留空使用應用程式專屬資料夾") },
                isError = invalidFolder, modifier = Modifier.fillMaxWidth().testTag("oauth-folder"))
            SettingsHint("請選用只授權專屬資料夾的應用程式。指定子資料夾只會限制備份位置，授權仍涵蓋整個專屬資料夾。")
            ExpandableDetails("註冊應用程式時的回呼網址", "oauth-redirect") {
                SelectionContainer { Text("pcloud-oauth://${LocalContext.current.packageName}", color = Accent) }
            }
        }
        Text("取得備份檔的人可以讀取帳戶、交易和私人備註。請避免使用共用資料夾。", color = Caution)
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("oauth-consent")
            .toggleable(consent, role = Role.Checkbox, onValueChange = { consent = it }),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Checkbox(checked = consent, onCheckedChange = null)
            Text("我同意在 pCloud 儲存未加密的 ZIP 和 Excel")
        }
    }
}

@Composable
internal fun PasswordDialog(onDismiss: () -> Unit, onContinue: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("還原舊版 .mpf") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("請輸入建立這份備份時的復原密碼。解密後可先預覽帳本。", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(password, { password = it }, label = { Text("復原密碼") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        }
    }, confirmButton = {
        Button(onClick = { onContinue(password) }, enabled = password.isNotEmpty()) { Text("繼續") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupTimeDialog(initialMinute: Int, onDismiss: () -> Unit, onSave: (Int, Int) -> Unit) {
    val state = rememberTimePickerState(initialHour = initialMinute / 60, initialMinute = initialMinute % 60, is24Hour = true)
    AlertDialog(onDismissRequest = onDismiss, title = { Text("每日備份時間") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            TimeInput(state)
            Text("依手機當地時間排程，省電或離線時可能延後。", color = Muted, style = MaterialTheme.typography.bodySmall)
        } },
        confirmButton = { TextButton(onClick = { onSave(state.hour, state.minute) }, modifier = Modifier.testTag("save-backup-time")) { Text("儲存時間") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}
