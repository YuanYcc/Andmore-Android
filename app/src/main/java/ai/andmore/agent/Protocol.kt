package ai.andmore.agent

import ai.andmore.device.WorkspaceTarget
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.mapNotNull { (k, v) ->
    v?.let { k to when (it) {
        is JsonElement -> it
        is Boolean -> JsonPrimitive(it)
        is Number -> JsonPrimitive(it)
        else -> JsonPrimitive(it.toString())
    } }
}.toMap())
fun arr(values: Iterable<JsonElement>) = JsonArray(values.toList())
fun JsonElement?.fields() = this as? JsonObject ?: JsonObject(emptyMap())
fun JsonElement?.items() = (this as? JsonArray).orEmpty()
fun JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull.orEmpty()
fun JsonObject.str(key: String) = get(key).text()
fun JsonObject.bool(key: String) = (get(key) as? JsonPrimitive)?.booleanOrNull
fun JsonObject.int(key: String) = (get(key) as? JsonPrimitive)?.intOrNull
fun JsonObject.num(key: String) = str(key).toDoubleOrNull()
fun jsonObject(raw: String): JsonObject =
    json.parseToJsonElement(raw) as? JsonObject ?: error("响应必须是 JSON 对象")

@Serializable
enum class Kind(val label: String) {
    GAME("游戏"), VIDEO("视频"), LIVE("直播"), MAP("地图"), PLACE("商家"), PRODUCT("商品"),
    WEB("来源"), LINK("跳转"), EMAIL("邮件"), FILE("文件"), APP("应用")
}

@Serializable
data class ResultCard(
    val kind: Kind,
    val title: String,
    val source: String,
    val url: String,
    val subtitle: String = "",
    val image: String? = null,
    val detail: String = "",
    val price: String? = null,
    val rating: String? = null,
    val navigation: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val localTarget: WorkspaceTarget? = null
)

data class Picture(val base64: String, val mime: String = "image/jpeg")
data class Message(val role: String, val text: String, val picture: Picture? = null)

@Serializable
enum class ReasoningEffort(val label: String) {
    DEFAULT("默认"), NONE("关闭"), MINIMAL("最少"), LOW("低"), MEDIUM("中"), HIGH("高"),
    XHIGH("XHIGH"), MAX("MAX"), ULTRA("ULTRA");
    val wire get() = name.lowercase().takeUnless { this == DEFAULT }
}

data class ModelConfig(
    val provider: String, val base: String, val key: String, val model: String,
    val requestUsage: Boolean = false,
    val onUsage: (UsageEvent) -> Unit = {},
    val reasoning: ReasoningEffort = ReasoningEffort.DEFAULT,
    val accessToken: (suspend () -> String)? = null
) {
    val ready get() = (accessToken != null || key.isNotBlank()) && base.isNotBlank() && model.isNotBlank()
}

open class ServiceError(message: String) : Exception(message)

data class ToolResult(
    val source: String,
    val data: JsonObject = obj(),
    val cards: List<ResultCard> = emptyList(),
    val error: String? = null,
    val sensitive: Boolean = false,
    val live: Boolean = true
) {
    fun wire(): JsonObject = obj(
        "source" to source, "origin" to if (live) "live_query" else "link_or_local",
        "observed_at" to java.time.Instant.now().toString(),
        "ok" to (error == null), "error" to error, "data" to data,
        "items" to arr(cards.map { json.encodeToJsonElement(ResultCard.serializer(), it) })
    )
}

enum class Capability { INTERNET, LOCATION, SCREEN, EXTERNAL_LINK, USER_DOCUMENT, ACCESSIBILITY }
data class Tool(
    val name: String,
    val label: String,
    val description: String,
    val schema: JsonObject,
    val permissions: Set<Capability>,
    val source: String,
    val timeoutMs: Long = 22_000,
    val serial: Boolean = false,
    val run: suspend (JsonObject) -> ToolResult
)
data class FunctionCall(val id: String, val name: String, val args: JsonObject, val valid: Boolean = true)

private val steamAppPath = Regex("^https://store\\.steampowered\\.com/app/(\\d+)(?:[/?#]|$)", RegexOption.IGNORE_CASE)

internal fun ResultCard.identityKey(): String {
    localTarget?.let { return "local:${it.resource}" }
    if (url.isNotBlank()) {
        steamAppPath.find(url)?.let { return "steam:${it.groupValues[1]}" }
        val parsed = runCatching { Http.endpoint(url) }.getOrNull()
        if (parsed != null) return parsed.newBuilder().fragment(null).build().toString().trimEnd('/')
        return url.substringBefore('#').trimEnd('/')
    }
    return "$kind:$source:$title"
}
