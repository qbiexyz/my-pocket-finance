package com.qbiexyz.mypocketfinance.backup

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.UUID

data class FolderStatus(val folder: String? = null, val savedAt: Long? = null, val warning: String? = null)
class FolderBackupException(message: String) : IllegalStateException(message)

/** Manual portable backups. Never scheduled, and independent of pCloud and app-private history. */
internal class FolderBackup(
    private val prefs: SharedPreferences,
    private val docs: FolderDocuments
) {
    constructor(context: Context) : this(
        context.getSharedPreferences("folder_backup_v1", Context.MODE_PRIVATE),
        SafFolderDocuments(context.contentResolver)
    )

    fun status() = FolderStatus(
        prefs.getString("label", null),
        prefs.getLong("saved", 0).takeIf { it > 0 },
        warning()
    )

    private fun warning(): String? {
        if (pending() != null) return INTERRUPTED
        val names = prefs.all.keys.filter { it.startsWith(CLEANUP) }
        if (names.isEmpty()) return prefs.getString("prior_warning", null)
        val name = names.first().removePrefix(CLEANUP)
        val count = if (names.size > 1) "等 ${names.size} 個檔案" else ""
        return "手機資料夾可能還有未加密的 $name$count。另存時會重試清理，無法確認的檔案請用檔案管理員核對後手動清除。"
    }

    // Do not keep the old folder's URI or grants solely to clean up files after unbinding.
    private fun unbind() = prefs.edit().apply {
        val residual = pending() != null || prefs.all.keys.any { it.startsWith(CLEANUP) }
        clear()
        if (residual) putString("prior_warning",
            "原資料夾可能留有未加密的 MyPocketFinance-…-new.zip 或 -previous.zip，請先確認備份，再用檔案管理員手動清理。")
    }

    private fun selected() = prefs.getString("tree", null)?.let(Uri::parse)
    private fun tree() = selected() ?: throw FolderBackupException("請先選擇手機資料夾")

    suspend fun select(tree: Uri) = guarded("無法存取，請改選可讀寫的手機資料夾") {
        val old = selected()
        try {
            val label = docs.select(tree)
            if (old != null && old != tree) docs.release(old)
            val editor = if (old != tree && old != null) unbind() else prefs.edit()
            check(editor.putString("tree", tree.toString()).putString("label", label).commit())
        } catch (e: Exception) {
            if (old != tree) runCatching { docs.release(tree) }
            throw e
        }
    }

    suspend fun forget() = guarded("無法移除資料夾設定") {
        selected()?.let(docs::release)
        check(unbind().commit())
    }

    suspend fun read(uri: Uri): LedgerSnapshot = guarded("無法讀取所選 ZIP，請重新選擇") { decode(uri) }

    suspend fun readLatest(): LedgerSnapshot = guarded("無法讀取手機 ZIP，請確認資料夾權限") {
        val tree = tree()
        val latest = docs.find(tree, LedgerZip.FILE_NAME)
        val operation = pending()
        // Previewing never grants ownership or changes the user's files, including after reinstall.
        if (operation != null) {
            if (latest != null && matches(latest, operation.digest)) return@guarded decode(latest)
            val old = docs.find(tree, operation.previousName)
            if (old != null && matches(old, operation.previousDigest)) return@guarded decode(old)
            val staged = docs.find(tree, operation.newName)
            if (staged != null && latest == null) return@guarded decode(staged, operation.digest)
        }
        decode(latest ?: throw FolderBackupException("資料夾中找不到 MyPocketFinance.zip"))
    }

    private fun decode(file: Uri, expectedDigest: String? = null): LedgerSnapshot {
        val data = docs.read(file)
        return try {
            require(expectedDigest == null || digest(data) == expectedDigest)
            LedgerZip.decode(data).also {
                if (!it.hasLedger()) throw FolderBackupException("ZIP 中沒有可還原的帳本")
            }
        } catch (_: IllegalArgumentException) {
            throw FolderBackupException("ZIP 備份不完整、格式不符或帳本未通過驗證")
        } finally { data.fill(0) }
    }

    suspend fun save(snapshot: LedgerSnapshot) = guarded("另存失敗，請檢查空間或改選可讀寫的手機資料夾") {
        if (!snapshot.hasLedger()) throw FolderBackupException("尚無帳本可另存")
        val tree = tree()
        retryCleanup(tree)
        pending()?.let {
            // A first export interrupted after verification has no older archive to roll back to.
            if (it.verified && it.previousDigest == null && docs.find(tree, LedgerZip.FILE_NAME) == null) {
                val staged = docs.find(tree, it.newName)
                if (staged != null && staged.toString() == it.uri && matches(staged, it.digest))
                    rename(tree, staged, LedgerZip.FILE_NAME, it.digest)
            }
            settle(tree, it)
        }
        val current = docs.find(tree, LedgerZip.FILE_NAME)
        val previousDigest = if (current == null) null else prefs.getString("digest", null)
        if (current != null && (current.toString() != prefs.getString("owner", null) || !matches(current, previousDigest)))
            throw FolderBackupException(CONFLICT)

        val bytes = LedgerZip.encode(snapshot)
        try {
            val op = Swap(UUID.randomUUID().toString(), digest(bytes), previousDigest, System.currentTimeMillis())
            check(docs.find(tree, op.newName) == null && docs.find(tree, op.previousName) == null)
            val staged = docs.create(tree, op.newName)
            check(staged != current && docs.find(tree, op.newName) == staged && docs.read(staged).isEmpty())
            // SAF offers no atomic replace. Persist the unique name, URI and digest before writing any
            // private bytes. A crash before verification can leave only an untrusted staged document.
            check(prefs.edit().putString("swap", op.nonce).putString("new_uri", staged.toString())
                .putString("new_digest", op.digest).putString("old_digest", op.previousDigest)
                .putLong("new_time", op.time).putBoolean("verified", false).remove("prior_warning").commit())
            try {
                docs.write(staged, bytes)
                check(decode(staged, op.digest) == snapshot)
                check(prefs.edit().putBoolean("verified", true).commit())
                if (current != null) {
                    if (current != docs.find(tree, LedgerZip.FILE_NAME)) throw FolderBackupException(CONFLICT)
                    val previous = rename(tree, current, op.previousName, previousDigest)
                    check(prefs.edit().putString("old_uri", previous.toString()).commit())
                }
                rename(tree, staged, LedgerZip.FILE_NAME, op.digest)
            } catch (failure: Exception) {
                // A provider may have completed a rename without returning its reply.
                if (settle(tree, checkNotNull(pending()))) return@guarded
                throw failure
            }
            check(settle(tree, checkNotNull(pending())))
        } finally { bytes.fill(0) }
    }

    private data class Swap(
        val nonce: String, val digest: String, val previousDigest: String?, val time: Long,
        val uri: String? = null, val previousUri: String? = null, val verified: Boolean = false
    ) {
        val newName get() = "MyPocketFinance-$nonce-new.zip"
        val previousName get() = "MyPocketFinance-$nonce-previous.zip"
    }

    private fun pending(): Swap? = prefs.getString("swap", null)?.let {
        Swap(it, prefs.getString("new_digest", "").orEmpty(), prefs.getString("old_digest", null),
            prefs.getLong("new_time", 0), prefs.getString("new_uri", null), prefs.getString("old_uri", null),
            prefs.getBoolean("verified", false))
    }

    private fun rename(tree: Uri, file: Uri, name: String, digest: String?): Uri {
        if (docs.find(tree, name) != null || !matches(file, digest)) throw FolderBackupException(CONFLICT)
        val result = docs.rename(file, name)
        check(docs.find(tree, name) == result && matches(result, digest))
        return result
    }

    /** Finish a verified publish or restore the previous name. Never remove an unrecognized file. */
    private fun settle(tree: Uri, op: Swap): Boolean {
        // No rename was attempted before verification. Access to this file may still be broken,
        // so keep cleanup independent of both the last good receipt and the next export.
        if (!op.verified) {
            finish(tree, op.newName, op.uri, op.digest)
            return false
        }
        val latest = docs.find(tree, LedgerZip.FILE_NAME)
        val previous = docs.find(tree, op.previousName)
        val staged = docs.find(tree, op.newName)
        val published = latest != null && staged == null && matches(latest, op.digest)
        if (published) {
            check(prefs.edit().putString("owner", latest.toString()).putString("digest", op.digest)
                .putLong("saved", op.time).commit())
            finish(tree, op.previousName, op.previousUri, op.previousDigest)
        } else {
            if (op.previousDigest != null) {
                val restored = when {
                    latest == null && previous != null -> rename(tree, previous, LedgerZip.FILE_NAME, op.previousDigest)
                    latest != null && previous == null && matches(latest, op.previousDigest) -> latest
                    else -> throw FolderBackupException(INTERRUPTED)
                }
                check(prefs.edit().putString("owner", restored.toString()).commit())
            }
            finish(tree, op.newName, op.uri, op.digest)
        }
        return published
    }

    private fun finish(tree: Uri, name: String, uri: String?, sha: String?) {
        val editor = prefs.edit().remove("swap").remove("new_uri").remove("old_uri").remove("verified")
            .remove("new_digest").remove("old_digest").remove("new_time")
        val proof = if (sha != null && uri != null) "$sha|$uri" else MANUAL
        cleanup(editor, tree, name, proof)
        check(editor.commit())
    }

    private fun retryCleanup(tree: Uri) {
        val leftovers = prefs.all.filterKeys { it.startsWith(CLEANUP) }
        if (leftovers.isEmpty()) return
        val editor = prefs.edit()
        for ((key, proof) in leftovers) cleanup(editor, tree, key.removePrefix(CLEANUP), proof as String)
        check(editor.commit())
    }

    // A path-based document ID may now refer to an unrelated file. Require both exact identity
    // and bytes. After any mismatch, track only the name for a manual cleanup reminder.
    private fun cleanup(editor: SharedPreferences.Editor, tree: Uri, name: String, proof: String) {
        val key = CLEANUP + name
        try {
            val file = docs.find(tree, name)
            if (file != null) {
                if (proof == MANUAL || file.toString() != proof.substringAfter('|') ||
                    !matches(file, proof.substringBefore('|')) || file != docs.find(tree, name)) {
                    editor.putString(key, MANUAL)
                    return
                }
                docs.delete(file)
            }
            editor.remove(key)
        } catch (_: Exception) {
            editor.putString(key, proof)
        }
    }

    private fun digest(bytes: ByteArray): String =
        Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes), Base64.NO_WRAP)

    private fun matches(file: Uri, expected: String?): Boolean {
        if (expected == null) return false
        val bytes = docs.read(file)
        return try { digest(bytes) == expected } finally { bytes.fill(0) }
    }

    private suspend fun <T> guarded(message: String, action: () -> T): T = withContext(Dispatchers.IO) {
        lock.withLock {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: FolderBackupException) { throw e }
            catch (_: SecurityException) { throw FolderBackupException("資料夾或檔案權限已失效，請重新選擇") }
            catch (_: Exception) { throw FolderBackupException(message) }
        }
    }

    private companion object {
        val lock = Mutex()
        const val CONFLICT = "同名檔案不是上次另存的版本，請先移走原檔或改選資料夾"
        const val INTERRUPTED = "上次另存中斷，可能留有未加密的暫存檔，請先預覽手機 ZIP，再重試另存"
        const val CLEANUP = "cleanup:"
        const val MANUAL = "manual"
    }
}
