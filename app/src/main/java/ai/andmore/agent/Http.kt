package ai.andmore.agent

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class Http(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .callTimeout(80, TimeUnit.SECONDS)
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .build()
) {
    suspend fun get(url: String, vararg params: Pair<String, String?>, headers: Map<String, String> = emptyMap()): JsonObject =
        jsonObject(fetch("GET", endpoint(url, *params), headers = headers))

    // 公开 GET 专用。认证请求仍禁止重定向，且不会把凭据带到其它地址。
    internal suspend fun getPublicRedirects(url: String, vararg params: Pair<String, String?>,
                                           allowedPath: (String) -> Boolean): JsonObject = repeatRead(true) {
        val original = endpoint(url, *params)
        var target = original
        repeat(4) { hop ->
            try {
                return@repeatRead consume(request(target, "GET", null, emptyMap()), exactSuccess = true) { source ->
                    if (source.request(MAX_RESPONSE + 1)) throw ServiceError("服务返回内容超过大小限制")
                    jsonObject(source.readUtf8())
                }
            } catch (e: HttpStatus) {
                if (e.code !in setOf(301, 302, 303, 307, 308)) throw e
                val next = e.location?.let(target::resolve)
                if (hop == 3 || next == null || next == target || !next.isHttps ||
                    next.host != original.host || next.port != original.port ||
                    next.username.isNotEmpty() || next.password.isNotEmpty() || !allowedPath(next.encodedPath)) {
                    throw ServiceError("Steam 评价 HTTP ${e.code}：重定向未指向评价接口（${next?.encodedPath ?: "缺少目标"}）")
                }
                target = next
            }
        }
        throw ServiceError("Steam 评价重定向次数过多")
    }

    suspend fun post(url: String, body: JsonObject, headers: Map<String, String> = emptyMap(),
                     retry: Boolean = false): JsonObject =
        jsonObject(fetch("POST", endpoint(url), body, headers, retry))

    suspend fun postForm(url: String, vararg fields: Pair<String, String>): JsonObject {
        val body = FormBody.Builder().apply { fields.forEach { (name, value) -> add(name, value) } }.build()
        val request = Request.Builder().url(endpoint(url)).post(body).build()
        return consume(request, oauthErrors = true) { source ->
            if (source.request(100_001)) throw ServiceError("授权响应超过大小限制")
            val raw = source.readUtf8()
            if (raw.isBlank()) obj() else jsonObject(raw)
        }
    }

    private suspend fun fetch(method: String, url: HttpUrl, body: JsonObject? = null,
                              headers: Map<String, String> = emptyMap(), retry: Boolean = method == "GET"): String {
        val request = request(url, method, body, headers)
        return repeatRead(retry) {
            consume(request) { source ->
                if (source.request(MAX_RESPONSE + 1)) throw ServiceError("服务返回内容超过大小限制")
                source.readUtf8()
            }
        }
    }

    suspend fun image(url: HttpUrl): ByteArray = repeatRead(true) {
        consume(request(url, "GET", null, emptyMap())) { source ->
            if (source.request(2_000_001)) throw ServiceError("地图图像超过大小限制")
            source.readByteArray().also { bytes ->
                val png = bytes.size > 8 && bytes[0].toInt() and 0xff == 0x89 && bytes[1] == 0x50.toByte()
                val jpg = bytes.size > 2 && bytes[0].toInt() and 0xff == 0xff && bytes[1].toInt() and 0xff == 0xd8
                if (!png && !jpg) throw ServiceError("地图服务未返回图像，请检查静态地图 API 与配额")
            }
        }
    }

    suspend fun stream(url: HttpUrl, body: JsonObject, headers: Map<String, String>,
                       onHeaders: ((okhttp3.Headers) -> Unit)? = null, onEvent: (String) -> Unit) {
        // 流已经返回数据时不重放，避免重复显示或重复计费。
        consume(request(url, "POST", body, headers), onHeaders = onHeaders) { source ->
            val lines = mutableListOf<String>()
            fun flush() {
                if (lines.isNotEmpty()) onEvent(lines.joinToString("\n"))
                lines.clear()
            }
            while (!source.exhausted()) {
                val line = source.readUtf8LineStrict(MAX_RESPONSE).trimEnd('\r')
                if (line.isEmpty()) flush()
                else if (line.startsWith("data:")) lines += line.substring(5).trimStart()
                if (lines.sumOf { it.length } > MAX_RESPONSE) throw ServiceError("流式事件超过大小限制")
            }
            flush()
        }
    }

    private fun request(url: HttpUrl, method: String, body: JsonObject?, headers: Map<String, String>): Request {
        val builder = Request.Builder().url(url)
        headers.forEach { (key, value) -> builder.header(key, value) }
        return builder.method(method, body?.toString()?.toRequestBody("application/json".toMediaType())).build()
    }

    private suspend fun <T> consume(
        request: Request, oauthErrors: Boolean = false, exactSuccess: Boolean = false, onHeaders: ((okhttp3.Headers) -> Unit)? = null,
        read: (BufferedSource) -> T
    ): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            if (!it.isSuccessful || exactSuccess && it.code != 200) {
                                val reason = if (oauthErrors) runCatching {
                                    jsonObject(it.peekBody(4_096).string()).str("error")
                                }.getOrNull() else null
                                throw HttpStatus(it.code, reason == "invalid_grant", it.header("Location"))
                            }
                            onHeaders?.invoke(it.headers)
                            val value = read(it.body?.source() ?: throw ServiceError("服务返回空响应"))
                            if (continuation.isActive) continuation.resume(value)
                        } catch (e: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(e)
                        }
                    }
                }
            })
        }

    private suspend fun <T> repeatRead(retry: Boolean, read: suspend () -> T): T {
        try {
            return read()
        } catch (e: Exception) {
            val retryable = e is IOException || e is HttpStatus && (e.code == 429 || e.code in 500..599)
            if (!retry || !retryable) throw e
            delay(450)
            return read()
        }
    }

    companion object {
        private const val MAX_RESPONSE = 8_000_000L
        fun endpoint(url: String, vararg params: Pair<String, String?>): HttpUrl {
            val parsed = url.toHttpUrlOrNull() ?: throw ServiceError("地址无效，请使用 HTTPS")
            if (!parsed.isHttps || parsed.username.isNotEmpty() || parsed.password.isNotEmpty())
                throw ServiceError("服务地址必须使用 HTTPS，且不得在地址内包含登录信息")
            return parsed.newBuilder().apply {
                params.forEach { (key, value) -> if (value != null) addQueryParameter(key, value) }
            }.build()
        }
    }
}

class HttpStatus(val code: Int, val invalidGrant: Boolean = false, val location: String? = null) : Exception()

fun serviceMessage(e: Throwable): String = when (e) {
    is ServiceError -> e.message.orEmpty()
    is HttpStatus -> when (e.code) {
        401, 403 -> "服务拒绝授权（HTTP ${e.code}），请检查密钥、权限和区域限制"
        404 -> "服务地址或资源不存在（HTTP 404）"
        429 -> "服务请求受限（HTTP 429），请检查额度或稍后重试"
        else -> "服务请求失败（HTTP ${e.code}）"
    }
    is java.net.SocketTimeoutException -> "网络请求超时，请稍后重试"
    is IOException -> "网络连接失败，请检查连接或服务地址"
    is kotlinx.serialization.SerializationException -> "服务响应格式无法解析"
    else -> "服务返回异常，请检查配置或重试"
}

suspend fun <T> serviceAttempt(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
