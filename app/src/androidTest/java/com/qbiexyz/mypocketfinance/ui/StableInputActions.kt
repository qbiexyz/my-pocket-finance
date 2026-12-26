package com.qbiexyz.mypocketfinance.ui

import android.os.SystemClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule

/** The OS keyboard may resize the sheet independently of Compose's idle state.
 * Wait for a visible, stationary target, then inject exactly one physical tap. */
internal fun ComposeTestRule.waitForInputLayout(node: SemanticsNodeInteraction): SemanticsNodeInteraction {
    var bounds: Rect? = null
    var since = SystemClock.elapsedRealtime()
    waitUntil(10_000) {
        val rect = node.fetchSemanticsNode().boundsInRoot
        val now = SystemClock.elapsedRealtime()
        if (rect != bounds) { bounds = rect; since = now }
        !rect.isEmpty && now - since >= 350
    }
    return node.assertIsDisplayed()
}

internal fun ComposeTestRule.tapAfterScroll(node: SemanticsNodeInteraction) {
    waitForInputLayout(node.performScrollTo()).assertIsEnabled().performClick()
}
