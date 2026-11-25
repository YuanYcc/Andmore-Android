package ai.andmore.tools

import ai.andmore.agent.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject

class WebSearch(private val http: Http, private val key: String, private val base: String) {
    val configured get() = key.isNotBlank() && base.isNotBlank()

    suspend fun search(query: String, freshness: String? = null): List<ResultCard> {
        if (!configured) throw ServiceError("Web Search 未配置，请填写 Brave Search API Key 和地址")
        val raw = http.get(base, "q" to query, "count" to "8", "freshness" to freshness,
            "text_decorations" to "0", headers = mapOf("X-Subscription-Token" to key, "Accept" to "application/json"))
        if (raw["query"] == null && raw["web"] == null) throw ServiceError("Web Search 返回格式与 Brave Search 不兼容")
        return raw["web"].fields()["results"].items().mapNotNull { item ->
            val doc = item.fields()
            val url = doc.str("url").takeIf(String::isNotBlank)?.let { runCatching { Http.endpoint(it).toString() }.getOrNull() }
                ?: return@mapNotNull null
            val title = clean(doc.str("title")).takeIf(String::isNotBlank) ?: return@mapNotNull null
            ResultCard(Kind.WEB, title, "Brave Search", url, doc.str("age"), detail = clean(doc.str("description")).take(350))
        }
    }
}

data class MediaQuery(val query: String, val platform: String, val game: String, val channel: String,
                      val excludes: String, val spoilers: Boolean)

class Media(
    private val http: Http, private val youtubeKey: String, private val twitchId: String,
    private val twitchToken: String, private val search: WebSearch, private val disabled: Set<String> = emptySet()
) {
    suspend fun find(q: MediaQuery, live: Boolean): ToolResult = coroutineScope {
        val selected = if (q.platform == "all") listOf("youtube", "twitch", "bilibili") else listOf(q.platform)
        val results = selected.associateWith { platform ->
            async {
                serviceAttempt {
                    if (platform in disabled) throw ServiceError("插件已关闭")
                    when (platform) {
                        "youtube" -> youtube(q, live)
                        "twitch" -> twitch(q, live)
                        "bilibili" -> bilibili(q, live)
                        else -> throw ServiceError("平台无效")
                    }
                }
            }
        }.mapValues { it.value.await() }
        val cards = results.values.flatMap { it.getOrNull().orEmpty() }
        val statuses = results.map { (platform, result) ->
            val raw = result.getOrNull().orEmpty()
            val message = result.exceptionOrNull()?.let(::serviceMessage)
            val status = when {
                message != null -> "unavailable"
                platform == "bilibili" -> "indexed_or_link"
                raw.isEmpty() -> "no_matching_results"
                else -> "results"
            }
            platform to obj("status" to status, "results" to raw.count { it.kind != Kind.LINK }, "error" to message)
        }.toTypedArray()
        val fallbacks = results.mapNotNull { (platform, result) ->
            if (result.isFailure && platform !in disabled) fallback(platform, q, live) else null
        }
        ToolResult("影音平台", obj("platforms" to obj(*statuses),
            "filter" to "关键词和剧透过滤只依据索引或平台返回的标题和简介"),
            (cards + fallbacks).take(18), error = if (results.values.all { it.isFailure }) "选中的平台查询均不可用，请查看配置状态或使用跳转链接" else null,
            live = cards.any { it.kind == Kind.LIVE && live || it.kind == Kind.VIDEO && it.source != "哔哩哔哩 · Brave 索引" })
    }

    private suspend fun youtube(q: MediaQuery, live: Boolean): List<ResultCard> {
        if (youtubeKey.isBlank()) throw ServiceError("YouTube Data API Key 未配置")
        val channel = q.channel.takeIf(String::isNotBlank)?.let {
            if (it.matches(Regex("UC[A-Za-z0-9_-]{22}"))) it
            else {
                val raw = http.get("https://www.googleapis.com/youtube/v3/channels", "key" to youtubeKey,
                    "part" to "id", "forHandle" to it)
                raw["items"].items().firstOrNull().fields().str("id").ifBlank {
                    throw ServiceError("找不到 YouTube 频道，请使用 @handle 或频道 ID")
                }
            }
        }
        val raw = http.get("https://www.googleapis.com/youtube/v3/search", "key" to youtubeKey, "part" to "snippet",
            "type" to "video", "maxResults" to "15", "q" to term(q).ifBlank { null }, "channelId" to channel,
            "eventType" to "live".takeIf { live })
        if (raw["items"] == null) throw ServiceError("YouTube 未返回有效查询列表")
        return raw["items"].items().mapNotNull {
            val item = it.fields()
            val id = item["id"].fields().str("videoId").takeIf { id -> id.matches(Regex("[A-Za-z0-9_-]{11}")) }
                ?: return@mapNotNull null
            val info = item["snippet"].fields()
            val title = clean(info.str("title"))
            val desc = clean(info.str("description"))
            if (title.isBlank() || !allowed("$title $desc", q)) return@mapNotNull null
            ResultCard(if (live) Kind.LIVE else Kind.VIDEO, title, "YouTube",
                link("https://www.youtube.com/watch", "v" to id), info.str("channelTitle"),
                info["thumbnails"].fields()["medium"].fields().str("url").ifBlank { null },
                if (live) "YouTube 实时查询：直播中" else info.str("publishedAt").take(10))
        }.take(6)
    }

    private suspend fun twitch(q: MediaQuery, live: Boolean): List<ResultCard> {
        if (twitchId.isBlank() || twitchToken.isBlank()) throw ServiceError("Twitch Client ID 或 OAuth Token 未配置")
        suspend fun get(path: String, vararg ps: Pair<String, String?>): List<JsonObject> {
            val raw = http.get("https://api.twitch.tv/helix/$path", *ps,
                headers = mapOf("Client-Id" to twitchId, "Authorization" to "Bearer ${twitchToken.removePrefix("Bearer ")}"))
            if (raw["data"] == null) throw ServiceError("Twitch 未返回有效查询列表")
            return raw["data"].items().map { it.fields() }
        }
        val game = q.game.ifBlank { q.query }
        val id = game.takeIf(String::isNotBlank)?.let {
            val games = get("games", "name" to it)
            games.firstOrNull()?.str("id")?.takeIf(String::isNotBlank)
                ?: get("search/categories", "query" to it, "first" to "10")
                    .firstOrNull { g -> normalized(g.str("name")) == normalized(it) }?.str("id")
        }
        val user = q.channel.trim().removePrefix("@")
        if (game.isNotBlank() && id == null && user.isBlank()) throw ServiceError("Twitch 未识别游戏分类，请使用完整游戏名")
        if (game.isNotBlank() && id == null && q.game.isNotBlank()) throw ServiceError("Twitch 未识别指定游戏分类")
        if (live) return get("streams", "game_id" to id, "user_login" to user.ifBlank { null }, "first" to "20")
            .filter { it.str("type") == "live" && allowed(it.str("title"), q) }
            .mapNotNull {
                val login = it.str("user_login").takeIf { s -> s.matches(Regex("[A-Za-z0-9_]+")) } ?: return@mapNotNull null
                ResultCard(Kind.LIVE, it.str("title").ifBlank { login }, "Twitch", "https://www.twitch.tv/$login",
                    "${it.str("user_name")} · ${it.str("game_name")}",
                    thumbnail(it.str("thumbnail_url")),
                    listOfNotNull("直播中", it.int("viewer_count")?.let { n -> "$n 人观看" }).joinToString(" · "))
            }.take(6)
        val userId = if (user.isBlank()) null else get("users", "login" to user).firstOrNull()?.str("id")
            ?: throw ServiceError("未找到该 Twitch 频道")
        if (id == null && userId == null) throw ServiceError("查询 Twitch 视频需要游戏名或主播账号")
        val data = if (userId != null) get("videos", "user_id" to userId, "first" to "20")
            else get("videos", "game_id" to id, "first" to "20")
        return data.filter { allowed("${it.str("title")} ${it.str("description")}", q) }.mapNotNull {
            val url = it.str("url").takeIf(String::isNotBlank) ?: return@mapNotNull null
            ResultCard(Kind.VIDEO, it.str("title"), "Twitch", url, it.str("user_name"),
                thumbnail(it.str("thumbnail_url")), it.str("duration"))
        }.take(6)
    }

    private suspend fun bilibili(q: MediaQuery, live: Boolean): List<ResultCard> {
        val fallback = fallback("bilibili", q, live)
        if (live || !search.configured) return listOfNotNull(fallback)
        val docs = search.search("site:bilibili.com/video ${term(q)} ${q.channel}".trim())
        return docs.filter {
            runCatching { Http.endpoint(it.url).host }.getOrNull() in setOf("www.bilibili.com", "m.bilibili.com", "bilibili.com") &&
                allowed("${it.title} ${it.detail}", q)
        }.take(5).map { it.copy(kind = Kind.VIDEO, source = "哔哩哔哩 · Brave 索引") } + listOfNotNull(fallback)
    }

    private fun fallback(platform: String, q: MediaQuery, live: Boolean): ResultCard? {
        val term = term(q).ifBlank { q.channel }
        val (name, url) = when (platform) {
            "youtube" -> "YouTube" to link("https://www.youtube.com/results", "search_query" to (term + if (live) " live" else ""))
            "twitch" -> "Twitch" to (q.channel.removePrefix("@").takeIf { it.matches(Regex("[A-Za-z0-9_]+")) }
                ?.let { "https://www.twitch.tv/$it" } ?: link("https://www.twitch.tv/search", "term" to term))
            "bilibili" -> "哔哩哔哩" to link(if (live) "https://search.bilibili.com/live" else "https://search.bilibili.com/all", "keyword" to term)
            else -> return null
        }
        return ResultCard(Kind.LINK, "在$name 查看", name, url, "平台搜索入口", detail = "未核实当前结果或直播状态")
    }

    private fun term(query: MediaQuery) = query.query.ifBlank { query.game }.trim()
    private fun thumbnail(value: String) = value.replace("{width}", "440").replace("{height}", "248")
        .replace("%{width}", "440").replace("%{height}", "248").replace("%440", "440").replace("%248", "248")
        .takeIf { it.startsWith("https://") }
    private fun normalized(value: String) = value.lowercase().filter(Char::isLetterOrDigit)
}

fun allowed(text: String, query: MediaQuery): Boolean {
    val danger = if (query.spoilers) listOf("剧透", "結局", "结局", "最终 Boss", "最終 Boss",
        "spoiler", "final boss", "ending", "post credits", "全剧情", "全劇情") else emptyList()
    val user = query.excludes.split(',', '，', '|').map(String::trim).filter(String::isNotBlank)
    return (danger + user).none { text.contains(it, ignoreCase = true) }
}
