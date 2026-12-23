package com.qbiexyz.mypocketfinance.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.qbiexyz.mypocketfinance.core.*

/** Device preferences refer to ledger IDs. Never write account names or amounts into the ledger. */
internal class FinancePreferences(private val prefs: SharedPreferences, upgraded: () -> Boolean) {
    constructor(context: Context) : this(context.getSharedPreferences("entry_preferences", Context.MODE_PRIVATE), {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.lastUpdateTime > info.firstInstallTime
    })

    init {
        // Mark new installs before the first import, even when they have no accounts yet.
        if (!prefs.contains(MIGRATED) && !prefs.contains("esun_id") && !upgraded()) {
            prefs.edit { putBoolean(MIGRATED, true) }
        }
    }

    var threshold: Long
        get() = prefs.getLong("settlement_threshold", CashForecast.DEFAULT_THRESHOLD_MINOR)
        set(value) {
            require(value >= 0)
            prefs.edit { putLong("settlement_threshold", value) }
        }

    // Capture the old inferred defaults once, without modifying the ledger or explicit selections.
    // An empty snapshot can be the initial value while Room is still loading.
    private fun migrateDefaults(snapshot: LedgerSnapshot) {
        if (prefs.contains(MIGRATED) || snapshot.accounts.isEmpty()) return
        synchronized(prefs) {
            if (prefs.contains(MIGRATED)) return
            val active = snapshot.accounts.filterNot { it.archived }
            val broker = selection(snapshot, "esun_id", banksOnly = true)
                ?: active.singleOrNull { it.kind == AccountKind.BANK && it.name.trim() == "玉山證券" }?.id
            val expense = active.minByOrNull(::legacyRank)?.id
            prefs.edit {
                if (!prefs.contains("expense_id")) putString("expense_id", expense)
                if (broker != null) {
                    if (!prefs.contains("settlement_id")) putString("settlement_id", broker)
                    putString("tw_auto_id", broker)
                }
                putBoolean(MIGRATED, true)
            }
        }
    }

    private fun legacyRank(account: Account): Int {
        val name = account.name.replace(" ", "").lowercase()
        return when {
            account.kind == AccountKind.CREDIT && ("玉山" in name || "unicard" in name) -> 0
            account.kind == AccountKind.CASH && name == "現金" -> 1
            account.kind == AccountKind.BANK && name.startsWith("玉山") -> 2
            account.kind == AccountKind.BANK && ("郵局" in name || "郵政" in name) -> 3
            account.kind == AccountKind.BANK && name.startsWith("上海") -> 4
            else -> 5
        }
    }

    fun automaticSettlement(snapshot: LedgerSnapshot): String? {
        migrateDefaults(snapshot)
        return selection(snapshot, "tw_auto_id", banksOnly = true)
    }

    fun settlement(snapshot: LedgerSnapshot): String? {
        migrateDefaults(snapshot)
        return selection(snapshot, "settlement_id", banksOnly = true) ?: automaticSettlement(snapshot)
    }

    fun expense(snapshot: LedgerSnapshot): String? {
        migrateDefaults(snapshot)
        return selection(snapshot, "expense_id", banksOnly = false) ?: LedgerInsights.defaultExpenseAccount(snapshot.accounts)?.id
    }

    private fun selection(snapshot: LedgerSnapshot, key: String, banksOnly: Boolean): String? {
        val id = prefs.getString(key, null) ?: return null
        return id.takeIf { snapshot.accounts.any { it.id == id && !it.archived && (!banksOnly || it.kind == AccountKind.BANK) } }
    }

    fun select(expense: String?, settlement: String?, automatic: String?) {
        prefs.edit {
            putString("expense_id", expense)
            putString("settlement_id", settlement)
            putString("tw_auto_id", automatic)
            putBoolean(MIGRATED, true)
        }
    }

    private companion object {
        const val MIGRATED = "defaults_v1_initialized"
    }
}
