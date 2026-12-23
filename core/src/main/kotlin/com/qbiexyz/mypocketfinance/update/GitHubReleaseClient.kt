package com.qbiexyz.mypocketfinance.update

import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

data class AppRelease(
    val version: String,
    val notes: String,
    val assetId: Long,
    val assetName: String,
    val size: Long,
    val sha256: String,
    val tag: String
)

class AppUpdateException(message: String) : Exception(message)

class UpdateHttpResponse(
    val code: Int,
    val body: InputStream = byteArrayOf().inputStream(),
    val length: Long = -1,
    val location: String? = null,
    private val disconnect: () -> Unit = {}
) : Closeable {
    override fun close() { try { body.close() } finally { disconnect() } }
}

/** GET only; injectable so authentication, redirects and streaming can be tested offline. */
fun interface UpdateHttpTransport {
    fun get(url: String, headers: Map<String, String>): UpdateHttpResponse
}

class GitHubReleaseClient(
    private val transport: UpdateHttpTransport = GitHubUpdateTransport()
) {
    fun check(currentVersion: String): AppRelease? {
        verifyRepository()
        val release = request("$ROOT/releases/latest", raw = false).use { response ->
            if (response.code == 404) return null
            parseObject(response)
        }
        if (release["draft"]?.jsonPrimitive?.booleanOrNull != false ||
            release["prerelease"]?.jsonPrimitive?.booleanOrNull != false) {
            throw AppUpdateException("GitHub 尚未提供正式更新版本")
        }
        val tag = release["tag_name"]?.jsonPrimitive?.contentOrNull ?: invalidMetadata()
        val version = tag.removePrefix("v")
        if (!isNewer(version, currentVersion.substringBefore('-'))) return null
        val expectedName = "MyPocketFinance-$version.apk"
        val assets = release["assets"]?.jsonArray?.map { it.jsonObject } ?: invalidMetadata()
        val apk = assets.singleOrNull { it["name"]?.jsonPrimitive?.contentOrNull == expectedName }
            ?: throw AppUpdateException("新版尚未附上完整 APK，請稍後再檢查")
        val id = assetId(apk)
        val size = apk["size"]?.jsonPrimitive?.longOrNull ?: invalidMetadata()
        if (size !in 1..MAX_APK_BYTES) throw AppUpdateException("更新 APK 大小超出允許範圍")
        val digest = digest(apk) ?: checksumFromAsset(assets, expectedName)
        return AppRelease(version, release["body"]?.jsonPrimitive?.contentOrNull.orEmpty().take(20_000),
            id, expectedName, size, digest, tag)
    }

    fun download(release: AppRelease, destination: OutputStream, onProgress: (Int) -> Unit = {}) {
        if (!SHA256.matches(release.sha256) || release.assetId <= 0 || release.size !in 1..MAX_APK_BYTES ||
            release.assetName != "MyPocketFinance-${release.version}.apk") invalidMetadata()
        verifyRepository()
        request("$ROOT/releases/assets/${release.assetId}", raw = true).use { response ->
            checkStatus(response.code)
            if (response.length >= 0 && response.length != release.size) {
                throw AppUpdateException("更新 APK 大小與版本資訊不符，請重新檢查更新")
            }
            val hash = MessageDigest.getInstance("SHA-256")
            var total = 0L
            var lastProgress = -1
            val buffer = ByteArray(64 * 1024)
            onProgress(0)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                val count = response.body.read(buffer)
                if (count == -1) break
                total += count
                if (total > release.size) throw AppUpdateException("更新 APK 大小不正確，已停止下載")
                hash.update(buffer, 0, count)
                destination.write(buffer, 0, count)
                val progress = (total * 99 / release.size).toInt()
                if (progress != lastProgress) { onProgress(progress); lastProgress = progress }
            }
            if (total != release.size || !MessageDigest.isEqual(hash.digest(), hexBytes(release.sha256))) {
                throw AppUpdateException("更新 APK 校驗失敗，請重新下載")
            }
            destination.flush()
            onProgress(100)
        }
    }

    private fun verifyRepository() {
        val repository = request(ROOT, raw = false).use(::parseObject)
        if (repository["full_name"]?.jsonPrimitive?.contentOrNull != REPOSITORY ||
            repository["private"]?.jsonPrimitive?.booleanOrNull != false) invalidMetadata()
    }

    private fun checksumFromAsset(assets: List<JsonObject>, apkName: String): String {
        val checksum = assets.singleOrNull { it["name"]?.jsonPrimitive?.contentOrNull == "SHA256SUMS.txt" }
            ?: throw AppUpdateException("新版缺少 SHA-256 校驗資訊，暫時無法安全更新")
        val bytes = request("$ROOT/releases/assets/${assetId(checksum)}", raw = true).use {
            readBytes(it, 128 * 1024)
        }
        digest(checksum)?.let { expected ->
            if (!MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(bytes), hexBytes(expected))) {
                throw AppUpdateException("版本校驗資訊不一致，請稍後重新檢查")
            }
        }
        val matches = bytes.toString(Charsets.UTF_8).lineSequence().mapNotNull { line ->
            Regex("^([0-9a-fA-F]{64})[ \\t]+\\*?([^ \\t]+)[ \\t]*$").matchEntire(line.trim())
        }.filter { it.groupValues[2] == apkName }.toList()
        if (matches.size != 1) throw AppUpdateException("新版缺少 APK 的有效校驗資訊")
        return matches.single().groupValues[1].lowercase()
    }

    private fun assetId(asset: JsonObject): Long {
        if (asset["state"]?.jsonPrimitive?.contentOrNull != "uploaded") invalidMetadata()
        return asset["id"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 } ?: invalidMetadata()
    }

    private fun digest(asset: JsonObject): String? {
        val value = asset["digest"]?.jsonPrimitive?.contentOrNull ?: return null
        if (!value.startsWith("sha256:") || !SHA256.matches(value.removePrefix("sha256:"))) {
            throw AppUpdateException("版本 SHA-256 校驗資訊格式不正確")
        }
        return value.removePrefix("sha256:")
    }

    private fun request(path: String, raw: Boolean): UpdateHttpResponse {
        var uri = URI("https://api.github.com$path")
        repeat(4) { redirectCount ->
            validateUrl(uri)
            val headers = mutableMapOf(
                "Accept" to if (raw) "application/octet-stream" else "application/vnd.github+json",
                "User-Agent" to "MyPocketFinance-Android",
                "X-GitHub-Api-Version" to "2022-11-28"
            )
            val response = transport.get(uri.toASCIIString(), headers)
            if (response.code !in 300..399) return response
            val location = response.location
            response.close()
            if (!raw || redirectCount == 3 || response.code !in listOf(301, 302, 303, 307, 308) || location == null) {
                throw AppUpdateException("GitHub 更新下載重新導向異常，請稍後重試")
            }
            uri = try { uri.resolve(location) } catch (_: IllegalArgumentException) {
                throw AppUpdateException("GitHub 更新下載網址不正確")
            }
            validateUrl(uri)
        }
        throw AppUpdateException("GitHub 更新下載重新導向次數過多")
    }

    private fun validateUrl(uri: URI) {
        val allowedApiPath = uri.path == ROOT || uri.path == "$ROOT/releases/latest" ||
            Regex("$ROOT/releases/assets/[1-9][0-9]*").matches(uri.path.orEmpty())
        if (uri.scheme != "https" || uri.host !in ALLOWED_HOSTS || uri.port != -1 || uri.userInfo != null ||
            uri.fragment != null || (uri.host == "api.github.com" &&
                (!allowedApiPath || uri.rawPath != uri.path || uri.rawQuery != null))) {
            throw AppUpdateException("GitHub 更新下載網址不受信任，已停止下載")
        }
    }

    private fun parseObject(response: UpdateHttpResponse): JsonObject = try {
        Json.parseToJsonElement(readBytes(response, 2 * 1024 * 1024).toString(Charsets.UTF_8)).jsonObject
    } catch (error: AppUpdateException) { throw error }
    catch (_: IllegalArgumentException) { throw AppUpdateException("GitHub 更新回應格式不正確") }

    private fun readBytes(response: UpdateHttpResponse, maximum: Int): ByteArray {
        checkStatus(response.code)
        if (response.length > maximum) throw AppUpdateException("GitHub 更新回應超過大小上限")
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = response.body.read(buffer)
            if (count == -1) break
            if (output.size() + count > maximum) throw AppUpdateException("GitHub 更新回應超過大小上限")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun checkStatus(code: Int) {
        if (code == 200) return
        throw AppUpdateException(when (code) {
            401 -> "GitHub 更新連線無法授權，請從 GitHub 下載本次更新"
            403 -> "GitHub 暫時拒絕存取或已達請求上限，請稍後重試"
            404 -> "找不到公開更新專案或 APK，請稍後重新檢查更新"
            429 -> "GitHub 請求過於頻繁，請稍後再試"
            else -> "GitHub 更新暫時無法完成（HTTP $code）"
        })
    }

    companion object {
        const val REPOSITORY = "qbiexyz/my-pocket-finance"
        const val ROOT = "/repos/$REPOSITORY"
        const val MAX_APK_BYTES = 200L * 1024 * 1024
        private val ALLOWED_HOSTS = setOf("api.github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
        private val SHA256 = Regex("[0-9a-fA-F]{64}")
        private fun invalidMetadata(): Nothing = throw AppUpdateException("GitHub 更新版本資訊不完整或格式不正確")
        private fun versionParts(version: String): List<Long> {
            if (!Regex("[0-9]+\\.[0-9]+\\.[0-9]+").matches(version)) invalidMetadata()
            return version.split('.').map { it.toLongOrNull() ?: invalidMetadata() }
        }
        fun isNewer(candidate: String, current: String): Boolean {
            val a = versionParts(candidate)
            val b = versionParts(current)
            for (i in a.indices) if (a[i] != b[i]) return a[i] > b[i]
            return false
        }
        fun hexBytes(value: String): ByteArray = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}

/** The caller decides every redirect; finite timeouts and streams avoid buffering an APK in memory. */
class GitHubUpdateTransport : UpdateHttpTransport {
    override fun get(url: String, headers: Map<String, String>): UpdateHttpResponse {
        val connection = URI(url).toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.requestMethod = "GET"
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            headers.forEach(connection::setRequestProperty)
            val code = connection.responseCode
            return UpdateHttpResponse(code,
                if (code == 200) connection.inputStream else byteArrayOf().inputStream(),
                connection.contentLengthLong, connection.getHeaderField("Location"), connection::disconnect)
        } catch (error: Exception) { connection.disconnect(); throw error }
    }
}
