package ai.andmore.tools

import ai.andmore.agent.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.time.Instant

internal class DailyPlatforms(private val http: Http, private val web: WebSearch) {
    suspend fun douyin(query: String, token: String): ToolResult {
        requireQuery(query)
        val entry = ResultCard(Kind.LINK, "在抖音搜索", "抖音",
            link("https://www.douyin.com/search/" + java.net.URLEncoder.encode(query, Charsets.UTF_8.name()).replace("+", "%20")),
            detail = "打开平台查看当前结果")
        if (token.isBlank()) return ToolResult("抖音", cards = listOf(entry),
            error = "抖音关键词查询尚未配置授权令牌", live = false)
        val result = serviceAttempt {
            val raw = http.get("https://open.douyin.com/video/search/", "keyword" to query,
                "cursor" to "0", "count" to "10", headers = mapOf("access-token" to token))
            val data = raw["data"].fields()
            val code = data.int("error_code") ?: raw["extra"].fields().int("error_code")
            if (code != 0 || data["list"] == null) throw ServiceError(
                "抖音未返回关键词结果，请核对 video.search 授权及已登记的关键词" +
                    (code?.takeIf { it != 0 }?.let { "（错误码 $it）" } ?: ""))
            data["list"].items().take(8).mapNotNull {
                val item = it.fields()
                val url = shareUrl(item.str("share_url"), setOf("douyin.com", "iesdouyin.com")) ?: return@mapNotNull null
                val title = item.str("title").takeIf(String::isNotBlank) ?: return@mapNotNull null
                ResultCard(Kind.VIDEO, title.take(250), "抖音开放平台", url, item.str("nickname"),
                    image = shareUrl(item.str("cover"), setOf("byteimg.com", "douyinpic.com")))
            }
        }
        return result.fold({ ToolResult("抖音开放平台", obj("query" to query), it + entry) },
            { ToolResult("抖音", cards = listOf(entry), error = serviceMessage(it), live = false) })
    }

    suspend fun wechatArticles(query: String): ToolResult {
        requireQuery(query)
        val results = web.search(query, scope = "mp.weixin.qq.com")
        val cards = results.cards.filter {
            shareUrl(it.url, setOf("mp.weixin.qq.com")) != null
        }.map { it.copy(source = "微信公众号 · ${it.source} 索引") }
        return ToolResult("微信公众号公开网页索引 · ${results.provider.label}", results.metadata(query), cards)
    }

    suspend fun gmail(query: String, token: String): ToolResult = coroutineScope {
        if (token.isBlank()) throw ServiceError("Gmail 未配置有权读取邮件的 Google OAuth 访问令牌")
        val headers = mapOf("Authorization" to "Bearer ${token.removePrefix("Bearer ").trim()}")
        val base = "https://gmail.googleapis.com/gmail/v1/users/me/messages"
        val list = http.get(base, "q" to query.takeIf(String::isNotBlank), "maxResults" to "5", headers = headers)
        val ids = list["messages"].items().map { it.fields().str("id") }
            .filter { it.matches(Regex("[A-Za-z0-9_-]{4,128}")) }.distinct().take(5)
        val messages = ids.map { id ->
            async {
                serviceAttempt {
                    val message = http.get("$base/$id", "format" to "metadata",
                        "metadataHeaders" to "Subject", "metadataHeaders" to "From",
                        "fields" to "id,threadId,internalDate,payload(headers),snippet", headers = headers)
                    val fields = message["payload"].fields()["headers"].items().map { it.fields() }
                    fun header(name: String) = fields.firstOrNull { it.str("name").equals(name, true) }
                        ?.str("value").orEmpty().take(260)
                    val date = message.str("internalDate").toLongOrNull()?.let { Instant.ofEpochMilli(it).toString() }.orEmpty()
                    val thread = message.str("threadId").takeIf { it.matches(Regex("[A-Za-z0-9_-]{4,128}")) } ?: id
                    ResultCard(Kind.EMAIL, header("Subject").ifBlank { "（无主题）" }, "Gmail API",
                        "https://mail.google.com/mail/u/0/#all/$thread",
                        listOf(header("From"), date).filter(String::isNotBlank).joinToString(" · "),
                        detail = message.str("snippet").take(300))
                }
            }
        }.map { it.await() }
        val cards = messages.mapNotNull { it.getOrNull() }
        val errors = messages.mapNotNull { it.exceptionOrNull()?.let(::serviceMessage) }.distinct()
        ToolResult("Gmail API", obj("query" to query, "detail_errors" to arr(errors.map { kotlinx.serialization.json.JsonPrimitive(it) })),
            cards, error = errors.firstOrNull().takeIf { cards.isEmpty() }, sensitive = true)
    }

    private fun requireQuery(query: String) {
        if (query.isBlank()) throw ServiceError("请输入要搜索的关键词")
    }
}

private fun shareUrl(raw: String, domains: Set<String>): String? {
    val url = runCatching { Http.endpoint(raw) }.getOrNull() ?: return null
    return url.toString().takeIf { domains.any { domain -> url.host == domain || url.host.endsWith(".$domain") } }
}
