package ai.andmore.auth

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class OAuthCallback(val clientId: String? = null, val code: String? = null, val error: String? = null)

/** 官方 OAuth 回调只监听手机本机，过期、取消或完成时关闭端口。 */
internal class OAuthLoopback(private val state: String, private val registeredId: String?) : Closeable {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 500 }
    val redirect = "http://127.0.0.1:${server.localPort}/auth/callback"

    suspend fun await(): OAuthCallback = withContext(Dispatchers.IO) {
        while (true) {
            currentCoroutineContext().ensureActive()
            val socket = try { server.accept() } catch (_: SocketTimeoutException) { continue }
            val result = socket.use { client ->
                try {
                    client.soTimeout = 750
                    val target = target(client) ?: return@use null
                    val callback = parseOAuthCallback(target, state, registeredId)
                    // 浏览器即使已关闭，已验证且收到的授权代码仍可兑换。
                    runCatching { reply(client, callback != null) }
                    callback
                } catch (_: IOException) { null }
            }
            if (result != null) return@withContext result
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    private fun target(socket: Socket): String? {
        val input = socket.getInputStream().buffered()
        var remaining = 24_576
        val deadline = System.nanoTime() + 2_000_000_000L
        fun line(limit: Int): String? {
            val result = StringBuilder()
            while (result.length < limit && remaining-- > 0 && System.nanoTime() < deadline) {
                val byte = input.read()
                if (byte == -1) return null
                if (byte == '\n'.code) return result.toString().trimEnd('\r')
                result.append(byte.toChar())
            }
            return null
        }
        val parts = line(12_288)?.split(' ') ?: return null
        if (parts.size != 3 || parts[0] != "GET" || !parts[2].startsWith("HTTP/1.")) return null
        var host: String? = null
        while (true) {
            val header = line(8_192) ?: return null
            if (header.isEmpty()) break
            if (header.substringBefore(':').equals("host", ignoreCase = true)) {
                if (host != null) return null
                host = header.substringAfter(':').trim()
            }
        }
        if (host != "127.0.0.1:${server.localPort}") return null
        return parts[1]
    }

    private fun reply(socket: Socket, accepted: Boolean) {
        val message = if (accepted) "已收到授权结果。请返回 Andmore AI 查看登录状态。" else "此授权链接无效。请从 Andmore AI 重新登录。"
        val status = if (accepted) "200 OK" else "400 Bad Request"
        val body = """<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Andmore AI</title><p>$message</p><script>history.replaceState(null,"","/auth/result")</script>"""
            .toByteArray(Charsets.UTF_8)
        socket.getOutputStream().apply {
            write(("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
                "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n" +
                "Connection: close\r\nContent-Length: ${body.size}\r\n\r\n").toByteArray(Charsets.US_ASCII))
            write(body)
            flush()
        }
    }

    override fun close() = server.close()
}

internal fun parseOAuthCallback(target: String, state: String, registeredId: String?): OAuthCallback? {
    if (!target.startsWith("/auth/callback?") || '#' in target) return null
    val url = ("http://127.0.0.1" + target).toHttpUrlOrNull() ?: return null
    if (url.encodedPath != "/auth/callback") return null
    if (listOf("state", "code", "client_id", "error").any { url.queryParameterValues(it).size > 1 }) return null
    if (!equalState(url.queryParameter("state").orEmpty(), state)) return null
    val error = url.queryParameter("error")
    val code = url.queryParameter("code")
    if (error != null) return if (code == null) OAuthCallback(error = error) else null
    val returnedId = url.queryParameter("client_id")
    if (registeredId != null && returnedId != null && returnedId != registeredId) return null
    val id = registeredId ?: returnedId ?: return null
    if (!id.matches(Regex("[A-Za-z0-9._-]{3,160}")) || id == "dynamic_agent_client" ||
        code.isNullOrBlank() || code.length > 8_192) return null
    return OAuthCallback(clientId = id, code = code)
}
