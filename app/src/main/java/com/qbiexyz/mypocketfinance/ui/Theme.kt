package com.qbiexyz.mypocketfinance.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

internal val Caution = Color(0xFFFFD28A)
internal val Mint = Color(0xFF9EE7C5)
internal val Accent = Color(0xFFA6C8FF)
internal val Paper = Color(0xFFE5EBF3)
internal val Coral = Color(0xFFFFA595)
internal val Muted = Color(0xFFABB8C9)
internal val Ink = Color(0xFF0D141E)
internal val Panel = Color(0xFF172332)

private val PocketColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF102F53),
    primaryContainer = Color(0xFF22354C),
    onPrimaryContainer = Color(0xFFD5E4FF),
    secondary = Color(0xFFBCC9DC),
    onSecondary = Color(0xFF253345),
    secondaryContainer = Color(0xFF293B52),
    onSecondaryContainer = Color(0xFFD5E4FF),
    tertiary = Accent,
    onTertiary = Color(0xFF102F53),
    tertiaryContainer = Color(0xFF293B52),
    onTertiaryContainer = Paper,
    surfaceTint = Accent,
    inversePrimary = Color(0xFF365F90),
    inverseSurface = Paper,
    inverseOnSurface = Ink,
    surfaceDim = Ink,
    surfaceBright = Color(0xFF344358),
    surfaceContainerLowest = Ink,
    surfaceContainerLow = Panel,
    surfaceContainer = Color(0xFF1D2C3E),
    surfaceContainerHigh = Color(0xFF293B52),
    surfaceContainerHighest = Color(0xFF344358),
    outlineVariant = Color(0xFF43536A),
    errorContainer = Color(0xFF4A2923),
    onErrorContainer = Color(0xFFFFDAD1),
    background = Ink,
    onBackground = Paper,
    surface = Panel,
    onSurface = Paper,
    surfaceVariant = Color(0xFF293B52),
    onSurfaceVariant = Color(0xFFBCC9DC),
    outline = Color(0xFF7B8CA3),
    error = Coral,
    onError = Color(0xFF4A170C)
)

@Composable
fun PocketFinanceTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = PocketColors, shapes = Shapes(
        extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp),
        medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(24.dp)
    ), content = content)
}
