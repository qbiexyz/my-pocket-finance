package com.qbiexyz.mypocketfinance.ui

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag

/** Display-only masking; editors deliberately keep their original, unmasked input values. */
internal val LocalAmountsHidden = staticCompositionLocalOf { false }
private val LocalToggleAmounts = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
internal fun AmountPrivacy(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("display_preferences", android.content.Context.MODE_PRIVATE) }
    // Keep the existing key so upgrades retain the user's choice.
    var hidden by rememberSaveable { mutableStateOf(preferences.getBoolean("overview_hide_amounts", false)) }
    CompositionLocalProvider(LocalAmountsHidden provides hidden, LocalToggleAmounts provides {
        hidden = !hidden
        preferences.edit().putBoolean("overview_hide_amounts", hidden).apply()
    }, content = content)
}

@Composable
internal fun MoneyVisibilityButton(tag: String) {
    val hidden = LocalAmountsHidden.current
    IconButton(onClick = LocalToggleAmounts.current, modifier = Modifier.testTag(tag)) {
        Icon(if (hidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
            if (hidden) "顯示所有金額" else "隱藏所有金額", tint = Muted)
    }
}

@Composable
internal fun moneyFormatter(): (Long) -> String {
    val hidden = LocalAmountsHidden.current
    return remember(hidden) { { value -> if (hidden) "••••" else money(value) } }
}

@Composable
internal fun exactMoneyFormatter(): (Long) -> String {
    val hidden = LocalAmountsHidden.current
    return remember(hidden) { { value -> if (hidden) "••••" else exactMoney(value) } }
}

internal fun balanceColor(value: Long) = when { value < 0 -> Coral; value == 0L -> Muted; else -> Mint }
internal fun debtColor(value: Long) = when { value > 0 -> Coral; value == 0L -> Muted; else -> Mint }
