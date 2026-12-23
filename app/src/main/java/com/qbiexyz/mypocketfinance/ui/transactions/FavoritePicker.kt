package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.Favorite

/** Uses the persisted list order shared by settings, overview and encrypted backups. */
@Composable
internal fun FavoritePicker(favorites: List<Favorite>, busy: Boolean, onDismiss: () -> Unit, onSelect: (Favorite) -> Unit) {
    val format = moneyFormatter()
    SelectionSheet("套用常用項目", onDismiss, "cancel-favorite-picker") {
        if (favorites.isEmpty()) Text("還沒有常用項目，可在記帳時選擇「同時存為常用項目」。", color = Muted)
        else LazyColumn(Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * .55f).dp)
            .navigationBarsPadding().testTag("favorite-options")) {
            items(favorites, key = { it.id }) { favorite ->
                TextButton(onClick = { onSelect(favorite) }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("favorite-option-${favorite.id}")) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(favorite.title, fontWeight = FontWeight.SemiBold)
                        Text("${typeLabel(favorite.type)} · ${favorite.amountMinor?.let { "NT$ ${format(it)}" } ?: "每次輸入金額"}",
                            color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
