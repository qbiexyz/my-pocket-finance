package com.qbiexyz.mypocketfinance.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Device-only. Never part of LedgerSnapshot, backups, saved instance state, or logs. */
internal class AiCredentials(context: Context) {
    private val preferences = context.getSharedPreferences("ai_credentials", Context.MODE_PRIVATE)
    fun configured() = preferences.contains("sealed")
    fun model(): String = preferences.getString("model", null) ?: OpenAiClient.DEFAULT_MODEL
    fun save(newKey: String, model: String) {
        OpenAiClient.validateModel(model)
        if (newKey.isBlank()) { require(configured()) { "請先輸入 API key。" }; check(preferences.edit().putString("model", model).commit()); return }
        OpenAiClient.validateKey(newKey)
        val plain = newKey.toByteArray()
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key()); cipher.updateAAD(AAD)
            check(preferences.edit().putString("sealed", Base64.encodeToString(cipher.iv + cipher.doFinal(plain), Base64.NO_WRAP)).putString("model", model).commit()) { "無法儲存 AI 設定。" }
        } finally { plain.fill(0) }
    }
    fun read(): String {
        try {
            val saved = preferences.getString("sealed", null) ?: throw IllegalStateException()
            require(saved.length <= 2048)
            val bytes = Base64.decode(saved, Base64.NO_WRAP)
            require(bytes.size >= 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12))); cipher.updateAAD(AAD)
            val plain = cipher.doFinal(bytes.copyOfRange(12, bytes.size))
            return try { String(plain, Charsets.UTF_8).also(OpenAiClient::validateKey) } finally { plain.fill(0) }
        } catch (_: Exception) { throw IllegalStateException("無法讀取 API key，請重新輸入。") }
    }
    fun clear() { check(preferences.edit().clear().commit()) { "無法移除 AI 設定。" } }
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    companion object { private const val ALIAS = "mpf.ai.key.v1"; private val AAD = "MyPocketFinance:OpenAI:v1".toByteArray() }
}
