package com.qbiexyz.mypocketfinance.backup

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The session never enters ledger snapshots or device exports. */
internal class PCloudCredentials(context: Context) {
    private val preferences = context.getSharedPreferences("cloud_oauth", Context.MODE_PRIVATE)
    fun configured(): Boolean = preferences.contains("session")
    fun clear() { check(preferences.edit().clear().commit()) }

    class Connection(val session: PCloudSession, val clientId: String, val folder: String)

    fun save(connection: Connection) {
        val session = connection.session
        val plain = JSONObject().put("region", session.location).put("user", session.userId)
            .put("token", session.token).put("client", connection.clientId).put("folder", connection.folder)
            .toString().toByteArray(Charsets.UTF_8)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(AAD)
            val sealed = cipher.iv + cipher.doFinal(plain)
            check(preferences.edit().putString("session", Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()) { "無法保存 pCloud 備份設定" }
        } finally { plain.fill(0) }
    }

    fun read(): Connection {
        val saved = preferences.getString("session", null) ?: throw IllegalStateException("請先連線 pCloud")
        try {
            require(saved.length <= 32_768)
            val encrypted = Base64.decode(saved, Base64.NO_WRAP)
            require(encrypted.size in 28..24_576)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, encrypted.copyOfRange(0, 12)))
            cipher.updateAAD(AAD)
            val plain = cipher.doFinal(encrypted, 12, encrypted.size - 12)
            try {
                val json = JSONObject(plain.toString(Charsets.UTF_8))
                return Connection(PCloudSession(json.getLong("user"), json.getInt("region"), json.getString("token")),
                    json.getString("client"), json.getString("folder"))
            } finally { plain.fill(0) }
        } catch (_: Exception) {
            throw IllegalStateException("此手機無法解開備份設定，請重新連線 pCloud")
        }
    }

    private fun key(): SecretKey = synchronized(keyLock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }

    companion object {
        private const val ALIAS = "mypocketfinance-oauth-v1"
        private val AAD = "MPF_PCLOUD_SESSION_V1".toByteArray(Charsets.US_ASCII)
        private val keyLock = Any()
    }
}
