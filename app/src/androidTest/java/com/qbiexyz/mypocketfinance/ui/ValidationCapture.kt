package com.qbiexyz.mypocketfinance.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/** Stable compositor capture shared by new workflow tests; only synthetic debug screens. */
internal fun ComposeTestRule.captureValidation(name: String) {
    waitForIdle()
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.waitForIdleSync()
    Thread.sleep(250)
    val context = instrumentation.targetContext
    check(context.packageName.endsWith(".debug"))
    val fontScale = context.resources.configuration.fontScale
    val directory = File(context.cacheDir, "validation-workflows").apply { mkdirs() }
    val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
    File(directory, "$name-$fontScale.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bitmap.recycle()
}
