package ai.andmore.bridge

import ai.andmore.agent.ServiceError
import ai.andmore.agent.json
import ai.andmore.agent.obj
import ai.andmore.agent.str
import ai.andmore.agent.bool
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Serializable
internal data class BridgeDevice(
    val id: String = "", val name: String = "", val platform: String = "",
    @SerialName("seen_at") val seenAt: Long = 0
)

@Serializable
internal data class BridgeAccount(
    val token: String = "", val email: String = "", val device: BridgeDevice = BridgeDevice()
)

@Serializable
internal data class BridgeConnection(val base: String = "", val account: BridgeAccount = BridgeAccount()) {
    val signedIn get() = account.token.isNotBlank()
}

@Serializable
internal data class BridgeTask(
    val id: String, val source: String, val target: String, val prompt: String,
    val status: String, val result: String = "", val created: Long = 0, val updated: Long = 0
)

internal enum class BridgeScope(val title: String, val tools: Set<String>) {
    LOCATION("定位与地图", setOf("get_current_location", "search_nearby_places", "search_restaurants", "get_place_details", "get_directions", "search_food_delivery")),
    SCREEN("授权屏幕分析", setOf("capture_screen", "analyze_screen")),
    FILES("本机文件与应用资料", setOf("create_text_document", "list_shared_files", "find_shared_files",
        "reveal_shared_file", "read_shared_text", "move_shared_file", "inspect_installed_app", "find_device_apps", "download_file", "get_download_status")),
    PHONE("手机操作与跳转", setOf("control_phone_app", "open_application", "open_deep_link", "open_vpn_settings", "share_to_wechat")),
    SERVICES("已授权的邮件、Steam 库与 Linux", setOf("search_gmail_messages", "get_steam_library", "run_local_linux"))
}

internal class DeviceBridge(private val connection: BridgeConnection) {
    private val base: HttpUrl = connection.base.trim().toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    } ?: throw ServiceError("请输入有效的 HTTPS 服务器地址")
    val address: String get() = base.toString().trimEnd('/')

    suspend fun registrationOpen(): Boolean = json.decodeFromString<JsonObject>(request("health"))
        .bool("registration_open") == true

    suspend fun sendCode(email: String) {
        request("accounts/code", obj("email" to email.trim()))
    }

    suspend fun verify(email: String, code: String, name: String, cachedId: String): BridgeAccount =
        json.decodeFromString(request("accounts/verify", obj("email" to email.trim(), "code" to code.trim(),
            "name" to name.trim(), "platform" to "android", "device_id" to cachedId)))

    suspend fun logout() { request("accounts/logout", obj()) }

    suspend fun devices(): List<BridgeDevice> = json.decodeFromString(request("devices"))

    suspend fun tasks(): List<BridgeTask> = json.decodeFromString(request("tasks"))

    suspend fun send(target: String, prompt: String): BridgeTask =
        json.decodeFromString(request("tasks", obj("target" to target, "prompt" to prompt.trim())))

    suspend fun transition(id: String, action: String, result: String = ""): BridgeTask =
        json.decodeFromString(request("tasks/transition", obj("id" to id, "action" to action, "result" to result.take(4000))))

    private suspend fun request(route: String, payload: JsonObject? = null): String = suspendCancellableCoroutine { waiter ->
        val url = base.newBuilder().addPathSegments("api/v1/$route").build()
        val request = Request.Builder().url(url).header("Accept", "application/json").apply {
            connection.account.token.takeIf(String::isNotBlank)?.let { header("Authorization", "Bearer $it") }
            if (payload != null) post(payload.toString().toRequestBody("application/json".toMediaType()))
        }.build()
        val call = http.newCall(request)
        waiter.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (waiter.isActive) waiter.resumeWithException(ServiceError("无法连接 Andmore 服务器"))
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        val bytes = response.body?.byteStream()?.readNBytes(2 * 1024 * 1024 + 1)
                            ?: throw ServiceError("服务器没有返回内容")
                        if (bytes.size > 2 * 1024 * 1024) throw ServiceError("服务器返回的数据过大")
                        val body = bytes.toString(Charsets.UTF_8)
                        if (!response.isSuccessful) {
                            val detail = runCatching { json.decodeFromString<JsonObject>(body).str("error") }.getOrNull()
                            throw ServiceError(detail?.take(200)?.takeIf(String::isNotBlank) ?: "服务器返回 HTTP ${response.code}")
                        }
                        if (waiter.isActive) waiter.resume(body)
                    } catch (e: Exception) {
                        if (waiter.isActive) waiter.resumeWithException(e)
                    }
                }
            }
        })
    }

    private companion object {
        val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(16, TimeUnit.SECONDS).build()
    }
}
