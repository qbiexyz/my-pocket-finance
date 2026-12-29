package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.Favorite

/** Uses the same order as settings and the ledger backup. */
@Composable
internal fun FavoritePicker(
    favorites: List<Favorite>, busy: Boolean, onDismiss: () -> Unit,
    preview: (Favorite) -> FavoritePlan, onSelect: (FavoritePlan) -> Unit
) {
    val format = exactMoneyFormatter()
    SelectionSheet("常用範本", onDismiss, "cancel-favorite-picker") {
        var query by rememberSaveable { mutableStateOf("") }
        if (favorites.size > 4) ShortcutSearch("搜尋範本名稱", "favorite-search", query) { query = it }
        val results = favorites.filter { favorites.size <= 4 || it.title.contains(query.trim(), ignoreCase = true) }
        if (favorites.isEmpty()) Text("還沒有常用項目，可在記帳時選擇「同時存為常用項目」。", color = Muted)
        else if (results.isEmpty()) Text("找不到相符範本，請換個關鍵字。", color = Muted)
        else LazyColumn(Modifier.fillMaxWidth().heightIn(max = pickerHeight())
            .navigationBarsPadding().testTag("favorite-options")) {
            items(results, key = { it.id }) { favorite ->
                val plan = preview(favorite)
                TextButton(onClick = { onSelect(plan) }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("favorite-option-${favorite.id}")) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(favorite.title, fontWeight = FontWeight.SemiBold)
                        Text(plan.summary(format),
                            color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
