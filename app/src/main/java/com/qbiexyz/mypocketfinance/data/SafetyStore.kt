package com.qbiexyz.mypocketfinance.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.qbiexyz.mypocketfinance.core.LedgerJson
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Private, device-encrypted checkpoint before an import/restore replaces the active ledger. */
class SafetyStore private constructor(private val file: AtomicFile, private val compressed: Boolean) {
    constructor(context: Context) : this(AtomicFile(File(context.noBackupFilesDir, "before-restore.enc")), false)
    internal constructor(checkpoint: File) : this(AtomicFile(checkpoint), true)
    private val alias = if (compressed) "mpf-local-history-v1" else "mpf-restore-safety"
    fun exists() = file.baseFile.exists()
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }
    fun save(snapshot: LedgerSnapshot) {
        val plain = LedgerJson.format.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
        require(plain.size <= 8 * 1024 * 1024) { "帳本超過安全副本上限，已取消還原" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = try {
            if (!compressed) cipher.doFinal(plain) else {
                val buffer = java.io.ByteArrayOutputStream()
                java.util.zip.GZIPOutputStream(buffer).use { it.write(plain) }
                val zipped = buffer.toByteArray()
                try { cipher.doFinal(zipped) } finally { zipped.fill(0) }
            }
        } finally { plain.fill(0) }
        val out = file.startWrite()
        try { out.write(cipher.iv); out.write(data); file.finishWrite(out) }
        catch (e: Exception) { file.failWrite(out); throw e }
    }
    fun read(): LedgerSnapshot {
        if (compressed) require(file.baseFile.length() in 29L..(10L * 1024 * 1024))
        val bytes = file.readFully()
        require(bytes.size in 29..(20 * 1024 * 1024)) { "安全副本格式錯誤" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0,12))) }
        val plain = cipher.doFinal(bytes, 12, bytes.size - 12)
        return try {
            if (!compressed) LedgerJson.format.decodeFromString<LedgerSnapshot>(plain.toString(Charsets.UTF_8))
            else java.util.zip.GZIPInputStream(plain.inputStream()).use { input ->
                val output = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    require(output.size() + n <= 8 * 1024 * 1024) { "本機備份超過大小上限" }
                    output.write(chunk, 0, n)
                }
                LedgerJson.format.decodeFromString<LedgerSnapshot>(output.toString("UTF-8"))
            }
        } finally { plain.fill(0) }
    }
}
