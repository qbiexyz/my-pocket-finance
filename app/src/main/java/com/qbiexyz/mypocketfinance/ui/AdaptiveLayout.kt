package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Preserve readable text and full-size actions when font scaling leaves too little room. */
@Composable
internal fun AdaptivePair(
    modifier: Modifier = Modifier,
    equal: Boolean = false,
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val trailingWidth = maxWidth * .65f
        if (fontScale >= 1.3f || maxWidth < 260.dp) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                first(Modifier.fillMaxWidth())
                second(Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                first(Modifier.weight(1f))
                second(if (equal) Modifier.weight(1f) else Modifier.widthIn(max = trailingWidth))
            }
        }
    }
}

/** Exceptionally long amounts stay exact and can scroll; never round or ellipsize money. */
@Composable
internal fun AmountText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Paper,
    style: TextStyle = MaterialTheme.typography.titleLarge
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val minimum = minOf(14f, style.fontSize.value).sp
    val amountStyle = style.copy(color = color, fontFeatureSettings = "tnum", fontWeight = FontWeight.SemiBold)
    val minimumWidth = remember(text, amountStyle, density) {
        measurer.measure(text, style = amountStyle.copy(fontSize = minimum), softWrap = false, maxLines = 1).size.width
    }
    BoxWithConstraints(modifier) {
        if (minimumWidth > constraints.maxWidth) {
            Text(text, Modifier.horizontalScroll(rememberScrollState()), style = amountStyle.copy(fontSize = minimum), maxLines = 1, softWrap = false)
        } else {
            BasicText(text, style = amountStyle, maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = minimum, maxFontSize = style.fontSize, stepSize = 1.sp))
        }
    }
}
