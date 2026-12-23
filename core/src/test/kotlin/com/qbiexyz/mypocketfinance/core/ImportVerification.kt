package com.qbiexyz.mypocketfinance.core

import com.qbiexyz.mypocketfinance.backup.BackupCrypto
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File
import java.security.SecureRandom

/** Explicit local-only verification; never runs as part of CI tests or bundles the input. */
fun main(args: Array<String>) {
    require(args.size == 1)
    val snapshot = LedgerJson.format.decodeFromString<LedgerSnapshot>(File(args[0]).readText(Charsets.UTF_8))
    check(Ledger.validate(snapshot).isEmpty()) { "Imported ledger validation failed" }
    val plain = LedgerJson.format.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
    val random = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val password = java.util.Base64.getEncoder().encodeToString(random).toCharArray()
    val encrypted = BackupCrypto.encrypt(plain, password)
    val restored = LedgerJson.format.decodeFromString<LedgerSnapshot>(BackupCrypto.decrypt(encrypted, password).toString(Charsets.UTF_8))
    check(SnapshotChecks.compare(snapshot, restored).isEmpty()) { "Backup roundtrip differs from import" }
    check(snapshot.transactions.none { it.id == "TX-000003" }) { "Excluded void entry remains" }
    println("Verified ${snapshot.transactions.size} transactions, ${snapshot.accounts.size} accounts, ${snapshot.categories.size} categories; ledger validation and encrypted backup roundtrip passed.")
    password.fill('\u0000'); random.fill(0); plain.fill(0)
}
