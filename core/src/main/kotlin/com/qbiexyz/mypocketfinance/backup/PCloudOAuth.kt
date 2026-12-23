package com.qbiexyz.mypocketfinance.backup

import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.URI
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Base64

/** Opaque token, intentionally excluded from toString. Store only in device-protected credentials. */
class PCloudSession(val userId: Long, val location: Int, val token: String) {
    val host: String = when (location) {
        1 -> "api.pcloud.com"
        2 -> "eapi.pcloud.com"
        else -> throw CloudException("不支援此 pCloud 資料區域", reconnect = true)
    }
    init {
        if (userId <= 0L || token.length !in 1..4096 || token.any { it.code !in 33..126 })
            throw CloudException("pCloud 授權資料不完整，請重新連線", reconnect = true)
    }
}

/** https://docs.pcloud.com/methods/oauth_2.0/authorize.html */
object PCloudOAuth {
    private val redirect = Regex("pcloud-oauth://[a-zA-Z][a-zA-Z0-9_.]*/?")
    private val identifier = Regex("[a-zA-Z0-9_-]{1,256}")
    private val random = SecureRandom()

    fun newState(): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(32).also { random.nextBytes(it) })

    fun authorizeUrl(clientId: String, redirectUri: String, state: String): String {
        if (!identifier.matches(clientId)) throw CloudException("請確認 pCloud 應用程式識別碼")
        if (!redirect.matches(redirectUri) || !identifier.matches(state)) invalid()
        return "https://my.pcloud.com/oauth2/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("response_type", "token")
            .addQueryParameter("redirect_uri", redirectUri)
            .addQueryParameter("state", state)
            .build().toString()
    }

    /** Caller consumes the challenge once and checks its age. Never propagate URI exceptions. */
    fun parseCallback(callback: String, redirectUri: String, state: String): PCloudSession {
        if (callback.length > 8192 || !identifier.matches(state) || !redirect.matches(redirectUri)) invalid()
        val fields = try {
            val uri = URI(callback)
            if (uri.rawQuery != null || uri.rawPath !in listOf("", "/") ||
                "${uri.scheme}://${uri.rawAuthority}" != redirectUri.removeSuffix("/")) invalid()
            val params = mutableMapOf<String, String>()
            for (pair in (uri.rawFragment ?: invalid()).split('&')) {
                val split = pair.indexOf('=')
                if (split <= 0) invalid()
                val key = URLDecoder.decode(pair.substring(0, split), "UTF-8")
                val value = URLDecoder.decode(pair.substring(split + 1), "UTF-8")
                if (params.put(key, value) != null) invalid()
            }
            params
        } catch (_: Exception) { invalid() }
        if (fields["state"] != state) invalid()
        if (fields["error"] == "access_denied") throw CloudException("已取消 pCloud 授權")
        if ("error" in fields || fields["token_type"]?.equals("bearer", ignoreCase = true) == false) invalid()
        val account = fields["uid"] ?: fields["userid"] ?: invalid()
        if (fields["userid"]?.let { it != account } == true) invalid()
        val result = PCloudSession(
            account.toLongOrNull() ?: invalid(),
            fields["locationid"]?.toIntOrNull() ?: invalid(),
            fields["access_token"] ?: invalid()
        )
        if (fields["hostname"] != result.host) invalid()
        return result
    }

    private fun invalid(): Nothing = throw CloudException("無法確認 pCloud 授權回應，請重新連線")
}
