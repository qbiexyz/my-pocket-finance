package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource

/** Synthetic ledgers often reuse "cash" and "card". Keep the chosen account scoped to one test. */
class EntryDefaultRule(private val selected: String? = null) : ExternalResource() {
    private val preferences by lazy {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.qbiexyz.mypocketfinance.debug")
        context.getSharedPreferences("entry_preferences", Context.MODE_PRIVATE)
    }
    private var previous: String? = null

    override fun before() {
        previous = preferences.getString("expense_id", null)
        check(preferences.edit().putString("expense_id", selected).commit())
    }

    override fun after() {
        check(preferences.edit().putString("expense_id", previous).commit())
    }
}
