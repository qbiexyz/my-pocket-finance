package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.data.FinancePreferences
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.rules.ExternalResource

/** Investment forms are tested against an explicitly configured account, independent of its name. */
internal class SettlementDefaultsRule(private val id: String) : ExternalResource() {
    private val prefs by lazy {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".debug"))
        context.getSharedPreferences("entry_preferences", Context.MODE_PRIVATE)
    }
    private var previous: Map<String, String?> = emptyMap()
    private var initialized: Boolean? = null

    override fun before() {
        previous = listOf("settlement_id", "tw_auto_id").associateWith { prefs.getString(it, null) }
        initialized = prefs.getBoolean("defaults_v1_initialized", false).takeIf { prefs.contains("defaults_v1_initialized") }
        prefs.edit().putString("settlement_id", id).putString("tw_auto_id", id)
            .putBoolean("defaults_v1_initialized", true).apply()
    }

    override fun after() {
        val editor = prefs.edit()
        for ((key, value) in previous) editor.putString(key, value)
        val old = initialized
        if (old == null) editor.remove("defaults_v1_initialized") else editor.putBoolean("defaults_v1_initialized", old)
        editor.apply()
    }
}

class FinancePreferencesTest {
    private val prefs = InstrumentationRegistry.getInstrumentation().targetContext
        .getSharedPreferences("finance_defaults_test", Context.MODE_PRIVATE)
    private val bank = Account("bank", "交割銀行", AccountKind.BANK)
    private val broker = Account("broker", "玉山證券", AccountKind.BANK)
    private val daily = Account("daily", "日常卡片", AccountKind.CREDIT)
    private val legacy = Account("legacy", "玉山信用卡", AccountKind.CREDIT)
    private val ledger = LedgerSnapshot(accounts = listOf(bank, broker, daily, legacy))

    @Before @After fun clearTestPreferences() { prefs.edit().clear().apply() }

    @Test fun freshInstallIgnoresNamesEvenAfterFutureUpdatesAndImports() {
        val fresh = FinancePreferences(prefs) { false }
        assertNull(fresh.settlement(ledger))
        assertNull(fresh.automaticSettlement(ledger))
        assertEquals(daily.id, fresh.expense(ledger))
        val next = FinancePreferences(prefs) { true }
        assertNull(next.settlement(ledger))
        next.select(legacy.id, bank.id, bank.id)
        assertEquals(legacy.id, next.expense(ledger))
        assertEquals(bank.id, next.settlement(ledger))
        assertEquals(bank.id, next.automaticSettlement(ledger))
        next.select(legacy.id, bank.id, null)
        assertNull(next.automaticSettlement(ledger))
        assertEquals(bank.id, next.settlement(ledger))
    }

    @Test fun upgradeCapturesImplicitIdsOnceAfterLedgerLoadsAndSurvivesRename() {
        val upgrade = FinancePreferences(prefs) { true }
        assertNull(upgrade.settlement(LedgerSnapshot()))
        assertEquals(broker.id, upgrade.settlement(ledger))
        assertEquals(legacy.id, upgrade.expense(ledger))
        val renamed = ledger.copy(accounts = listOf(broker.copy(name = "交割戶"), bank.copy(name = broker.name),
            daily, legacy.copy(name = "我的信用卡")))
        val next = FinancePreferences(prefs) { true }
        assertEquals(broker.id, next.automaticSettlement(renamed))
        assertEquals(broker.id, next.settlement(renamed))
        assertEquals(legacy.id, next.expense(renamed))
        assertNull(next.settlement(ledger.copy(accounts = listOf(bank.copy(name = broker.name)))))
    }

    @Test fun explicitChoicesTakePriorityAndKeepTheOriginalAutomaticBroker() {
        prefs.edit().putString("settlement_id", bank.id).putString("esun_id", broker.id)
            .putString("expense_id", daily.id).apply()
        val upgrade = FinancePreferences(prefs) { true }
        val renamed = ledger.copy(accounts = listOf(broker.copy(name = "更名"), bank, daily, legacy))
        assertEquals(bank.id, upgrade.settlement(renamed))
        assertEquals(daily.id, upgrade.expense(renamed))
        assertEquals(broker.id, upgrade.automaticSettlement(renamed))
    }
}
