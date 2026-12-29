package com.qbiexyz.mypocketfinance.backup

import com.qbiexyz.mypocketfinance.core.*
import kotlinx.serialization.encodeToString
import java.security.MessageDigest

internal fun LedgerSnapshot.hasLedger() = accounts.isNotEmpty() || transactions.isNotEmpty() ||
    categories.isNotEmpty() || trash.isNotEmpty() || investments.isNotEmpty() ||
    favorites.isNotEmpty() || planning != PlanningData() || quickNames != LedgerSnapshot().quickNames

/** Export timestamps vary on every Room read. Preserve the order of every user-managed list. */
internal data class BackupContent(val ledger: String, val quotes: String) {
    fun reportKey(date: java.time.LocalDate, threshold: Long, bank: String?) =
        digest("v3|$ledger|$quotes|$date|$threshold|$bank")

    companion object {
        fun ledgerDigest(snapshot: LedgerSnapshot) =
            digest(LedgerJson.format.encodeToString(snapshot.copy(exportedAt = "", closeHistory = CloseHistory())))
        fun of(snapshot: LedgerSnapshot) = BackupContent(
            ledgerDigest(snapshot),
            digest(LedgerJson.format.encodeToString(snapshot.closeHistory))
        )
        private fun digest(text: String): String {
            val bytes = text.toByteArray()
            val hash = try { MessageDigest.getInstance("SHA-256").digest(bytes) } finally { bytes.fill(0) }
            return java.math.BigInteger(1, hash).toString(16).padStart(64, '0')
        }
    }
}
