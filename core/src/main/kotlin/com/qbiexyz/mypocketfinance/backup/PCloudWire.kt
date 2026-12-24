package com.qbiexyz.mypocketfinance.backup

import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

internal fun malformedCloudResponse(): Nothing =
    throw CloudException("pCloud 回應不完整，請確認雲端檔案後重試")

internal fun JsonObject.number(key: String): Long =
    (get(key) as? JsonPrimitive)?.longOrNull ?: malformedCloudResponse()

internal fun JsonObject.field(key: String): String =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: malformedCloudResponse()

internal fun JsonObject.entries(key: String): JsonArray =
    get(key) as? JsonArray ?: malformedCloudResponse()

/**
 * OAuth headers are added only to requests built here for the validated regional host.
 * The externally supplied CDN URL is fetched separately without any authorization.
 */
internal class PCloudWire(
    private val session: PCloudSession,
    private val checkActive: () -> Unit,
    private val onEvent: (CloudEvent) -> Unit,
    private val send: (Request) -> Response = { client.newCall(it).execute() }
) {
    fun json(
        stage: CloudStage,
        endpoint: String,
        vararg args: Pair<String, String>,
        file: Pair<String, ByteArray>? = null
    ): JsonObject {
        val readOnly = endpoint == "listfolder" || endpoint == "userinfo" || endpoint == "getfilelink"
        val params = listOf("timeformat" to "timestamp") + args
        val body = if (file == null) {
            FormBody.Builder().apply { params.forEach { (name, value) -> add(name, value) } }.build()
        } else {
            MultipartBody.Builder().setType(MultipartBody.FORM).apply {
                params.forEach { (name, value) -> addFormDataPart(name, value) }
                addFormDataPart("file", file.first, file.second.toRequestBody("application/octet-stream".toMediaType()))
            }.build()
        }
        val request = authorized(endpoint, if (readOnly) body else SingleWrite(body))
        for (tryNumber in 1..2) {
            try {
                return perform(stage, tryNumber, request) { response ->
                    val result = Json.parseToJsonElement(read(response, MAX_METADATA).decodeToString(throwOnInvalidSequence = true)).jsonObject
                    val code = result.number("result")
                    if (code != 0L) apiError(code)
                    result
                }
            } catch (failure: CloudException) {
                if (!readOnly || tryNumber != 1 || !failure.retryable || failure.httpCode == 429) throw failure
            }
        }
        error("Unreachable")
    }

    // A reused pCloud connection can close before the second response. Start a fresh
    // HTTP/1.1 connection for each call instead of retrying a possibly accepted write.
    private fun request(url: HttpUrl) = Request.Builder().url(url).header("Connection", "close")

    private fun authorized(endpoint: String, body: RequestBody): Request {
        val url = HttpUrl.Builder().scheme("https").host(session.host).addPathSegment(endpoint).build()
        return request(url).header("Authorization", "Bearer ${session.token}").post(body).build()
    }

    fun fetch(url: HttpUrl, size: Int, attempt: Int): ByteArray {
        val request = request(url).header("Accept-Encoding", "identity").build()
        return perform(CloudStage.DOWNLOAD, attempt, request, cdn = true) { response ->
            read(response, size).also { if (it.size != size) malformedCloudResponse() }
        }
    }

    fun archive(file: CloudFile): ByteArray {
        val form = FormBody.Builder().add("fileids", file.id.toString()).build()
        return perform(CloudStage.DOWNLOAD, 3, authorized("getzip", form)) { response ->
            val code = response.header("X-Error")?.toLongOrNull()
            if (code != null && code != 0L) apiError(code)
            val limit = file.size.toInt() + (file.size / 100).toInt() + 65536
            val outer = read(response, limit)
            try { unpackCloudFile(outer, file, checkActive) } finally { outer.fill(0) }
        }
    }

    private fun read(response: Response, limit: Int): ByteArray {
        val body = response.body ?: malformedCloudResponse()
        val declared = body.contentLength()
        if (declared > limit) malformedCloudResponse()
        val result = Buffer()
        val source = body.source()
        while (true) {
            checkActive()
            val count = source.read(result, minOf(65536L, limit + 1L - result.size))
            if (count == -1L) break
            if (count == 0L || result.size > limit) malformedCloudResponse()
        }
        if (declared >= 0 && declared != result.size) malformedCloudResponse()
        return result.readByteArray()
    }

    private inline fun <T> perform(
        stage: CloudStage, attempt: Int, request: Request, cdn: Boolean = false, decode: (Response) -> T
    ): T {
        checkActive()
        val start = System.nanoTime()
        var status: Int? = null
        onEvent(CloudEvent(stage, 0, null, true, attempt))
        try {
            return send(request).use { response ->
                status = response.code
                if (response.code != 200) httpError(response.code, cdn)
                checkActive()
                decode(response).also { checkActive() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: CloudException) {
            throw e
        } catch (_: SSLException) {
            throw CloudException("無法驗證 pCloud 安全連線")
        } catch (_: IOException) {
            checkActive()
            throw CloudException("pCloud 連線中斷或逾時，請稍後再試", retryable = true, httpCode = status)
        } catch (_: IllegalArgumentException) {
            malformedCloudResponse()
        } finally {
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            onEvent(CloudEvent(stage, elapsed, status, false, attempt))
        }
    }

    /** OkHttp may otherwise handle a server's retry indication by replaying a successful mutation. */
    private class SingleWrite(private val delegate: RequestBody) : RequestBody() {
        override fun contentType() = delegate.contentType()
        override fun contentLength() = delegate.contentLength()
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
    }

    private companion object {
        const val MAX_METADATA = 2 * 1024 * 1024
        val client by lazy {
            OkHttpClient.Builder()
                .protocols(listOf(Protocol.HTTP_1_1))
                .retryOnConnectionFailure(false)
                .followRedirects(false).followSslRedirects(false)
                .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(75, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS).build()
        }

        fun httpError(status: Int, cdn: Boolean): Nothing {
            if (cdn && status in setOf(401, 403, 404, 410))
                throw CloudException("pCloud 下載連結失效", retryable = true, httpCode = status)
            if (status == 401)
                throw CloudException("請重新授權 pCloud", reconnect = true, httpCode = status)
            val temporary = status in setOf(408, 423, 429) || status in 500..599
            val message = when (status) {
                403 -> "pCloud 未允許這項操作，請確認應用程式授權"
                429 -> "pCloud 請求過於頻繁，請稍後再試"
                else -> "pCloud 無法完成操作（HTTP $status）"
            }
            throw CloudException(message, retryable = temporary, httpCode = status)
        }

        fun apiError(code: Long): Nothing = throw when (code) {
            1000L, 2000L, 2094L -> CloudException("請重新授權 pCloud", reconnect = true)
            2001L, 2010L -> CloudException("請確認 pCloud 資料夾與檔名")
            2003L -> CloudException("pCloud 未允許這項操作，請確認應用程式授權")
            2002L, 2005L, 2009L -> CloudException("找不到 pCloud 項目，請重新讀取版本")
            2008L -> CloudException("pCloud 空間不足，請清出空間後重試")
            4000L -> CloudException("pCloud 請求過於頻繁，請稍後再試", retryable = true, httpCode = 429)
            else -> CloudException("pCloud 無法完成操作（$code）", retryable = code == 2041L || code in 5000L..5999L)
        }
    }
}
