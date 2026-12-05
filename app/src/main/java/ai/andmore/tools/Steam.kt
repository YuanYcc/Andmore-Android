package ai.andmore.tools

import ai.andmore.agent.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal
import java.util.Currency
import java.util.Locale

class Steam(private val http: Http, private val country: String) {
    private val base = "https://store.steampowered.com"
    private val region = country.uppercase(Locale.ROOT).takeIf { it in Locale.getISOCountries() } ?: "HK"
    private val profile = "https://steamcommunity.com/profiles"
    private fun listing(id: Int) = link("$base/app/$id/", "cc" to region)
    private fun cover(id: Int) = "https://cdn.cloudflare.steamstatic.com/steam/apps/$id/header.jpg"

    suspend fun search(query: String, recent: Boolean, casual: Boolean, deals: Boolean): ToolResult {
        if (query.isNotBlank() && !recent && !casual && !deals) {
            val raw = http.get("$base/api/storesearch/", "term" to query, "cc" to region, "l" to "schinese")
            if (raw.int("total") == null && raw["items"] == null) throw ServiceError("Steam 搜索响应缺少结果字段")
            val cards = raw["items"].items().take(8).mapNotNull {
                val item = it.fields()
                val id = item.int("id") ?: return@mapNotNull null
                val title = item.str("name").takeIf(String::isNotBlank) ?: return@mapNotNull null
                ResultCard(Kind.GAME, title, "Steam 商店", listing(id), region,
                    item.str("tiny_image").ifBlank { cover(id) }, price = money(item["price"].fields()))
            }
            return ToolResult("Steam 商店", obj("store_region" to region), cards)
        }
        val raw = http.get("$base/search/results/", "json" to "1", "count" to "12", "category1" to "998",
            "cc" to region, "l" to "schinese", "term" to query.takeIf(String::isNotBlank),
            "sort_by" to "Released_DESC".takeIf { recent }, "tags" to "597".takeIf { casual },
            "specials" to "1".takeIf { deals }, "hideprepurchase" to "1".takeIf { recent })
        if (raw["items"] == null) throw ServiceError("Steam 商店搜索响应缺少列表")
        val cards = raw["items"].items().take(8).mapNotNull {
            val item = it.fields()
            val image = item.str("logo")
            val id = item.int("id") ?: Regex("/apps/(\\d+)/").find(image)?.groupValues?.get(1)?.toIntOrNull()
                ?: return@mapNotNull null
            val title = item.str("name").takeIf(String::isNotBlank) ?: return@mapNotNull null
            ResultCard(Kind.GAME, title, "Steam 商店", listing(id), region, image.ifBlank { cover(id) })
        }
        return ToolResult("Steam 商店", obj("store_region" to region, "sort" to if (recent) "release_date" else "relevance",
            "casual_tag" to casual, "discount_filter" to deals,
            "note" to "列表价格未返回时须通过 get_game_details 查询"), cards)
    }

    suspend fun details(id: Int): ToolResult = coroutineScope {
        val app = async {
            val raw = http.get("$base/api/appdetails", "appids" to id.toString(), "cc" to region, "l" to "schinese")
            val data = raw[id.toString()].fields()["data"].fields()
            if (data.isEmpty()) throw ServiceError("Steam 商店未返回该游戏详情，可能存在地区限制")
            data
        }
        val reviews = async { ratings(id) }
        val data = app.await()
        val (rating, reviewError) = reviews.await()
        val score = rating?.takeIf { it.total > 0 }?.let {
            "${it.positive * 100 / it.total}% 好评 · ${it.total} 条" + if (it.histogram) "（趋势统计）" else ""
        }
        val price = data["price_overview"].fields()
        val amount = price.str("final_formatted").takeIf(String::isNotBlank) ?: if (data.bool("is_free") == true) "免费" else null
        val discount = price.int("discount_percent")
        val title = data.str("name").takeIf(String::isNotBlank) ?: throw ServiceError("Steam 未提供游戏名称")
        val date = data["release_date"].fields().str("date")
        val genres = data["genres"].items().map { it.fields().str("description") }.filter(String::isNotBlank)
        val req = data["pc_requirements"].fields()
        ToolResult("Steam 商店", obj(
            "app_id" to id, "store_region" to region, "price" to amount, "discount_percent" to discount,
            "initial_price" to price.str("initial_formatted").takeIf(String::isNotBlank),
            "currency" to price.str("currency").takeIf(String::isNotBlank), "release_date" to date,
            "genres" to arr(genres.map { kotlinx.serialization.json.JsonPrimitive(it) }),
            "pc_minimum" to clean(req.str("minimum")).take(1_200), "pc_recommended" to clean(req.str("recommended")).take(1_200),
            "languages" to clean(data.str("supported_languages")).take(1_000),
            "description" to clean(data.str("short_description")).take(700),
            "review_source" to rating?.source, "reviews" to score,
            "review_scope" to rating?.let { if (it.histogram) "Steam 公开评价趋势累计值，统计口径可能与商店汇总不同" else "Steam 公开评价汇总" },
            "review_error" to reviewError
        ), listOf(ResultCard(Kind.GAME, title, "Steam 商店", listing(id), listOf(region, date).filter(String::isNotBlank).joinToString(" · "),
            data.str("header_image").ifBlank { cover(id) }, genres.joinToString(" · "),
            amount?.let { if (discount != null && discount > 0) "$it（-$discount%）" else it }, score)))
    }

    private data class Rating(val positive: Long, val total: Long, val source: String, val histogram: Boolean = false)

    private suspend fun ratings(id: Int): Pair<Rating?, String?> {
        val route = "/appreviews/$id"
        val fallbackRoute = "/appreviewhistogram/$id"
        val direct = serviceAttempt {
            val response = http.getPublicRedirects("$base$route", "json" to "1", "num_per_page" to "1",
                "language" to "all", "purchase_type" to "all", "filter" to "all") { it.trimEnd('/') == route }
            val summary = response["query_summary"].fields()
            val total = summary.int("total_reviews")
            val positive = summary.int("total_positive")
            if (response.int("success") != 1 || total == null || positive == null || positive !in 0..total)
                throw ServiceError("Steam 未返回公开评价汇总")
            Rating(positive.toLong(), total.toLong(), "$base$route?json=1")
        }
        direct.getOrNull()?.let { return it to null }
        val directError = serviceMessage(checkNotNull(direct.exceptionOrNull()))
        android.util.Log.w("AndmoreSteam", "Steam 评价 appid=$id：$directError")
        // 用 Steam 商店自身的趋势图分桶汇总。recent 与 rollups 重叠，不加入累计。
        val fallback = serviceAttempt {
            val response = http.getPublicRedirects("$base$fallbackRoute", "l" to "english") { it.trimEnd('/') == fallbackRoute }
            val buckets = response["results"].fields()["rollups"].items()
            if (response.int("success") != 1 || buckets.isEmpty()) throw ServiceError("Steam 未返回公开评价趋势")
            var up = 0L
            var down = 0L
            for (value in buckets) {
                val bucket = value.fields()
                up += bucket.int("recommendations_up")?.takeIf { it >= 0 } ?: throw ServiceError("Steam 好评统计缺失")
                down += bucket.int("recommendations_down")?.takeIf { it >= 0 } ?: throw ServiceError("Steam 差评统计缺失")
            }
            Rating(up, up + down, "$base$fallbackRoute?l=english", histogram = true)
        }
        fallback.getOrNull()?.let { return it to null }
        val fallbackError = serviceMessage(checkNotNull(fallback.exceptionOrNull()))
        android.util.Log.w("AndmoreSteam", "Steam 评价趋势 appid=$id：$fallbackError")
        return null to "$directError；备用趋势：$fallbackError"
    }

    suspend fun library(key: String, steamId: String): ToolResult = coroutineScope {
        if (key.isBlank()) throw ServiceError("Steam Web API Key 未配置")
        if (!steamId.matches(Regex("[0-9]{17}"))) throw ServiceError("请在设置中关联个人 SteamID64")
        suspend fun player(method: String, vararg params: Pair<String, String>) =
            http.get("https://api.steampowered.com/IPlayerService/$method/v1/",
                "key" to key, "steamid" to steamId, *params)["response"].fields()
        val recent = async { serviceAttempt { player("GetRecentlyPlayedGames", "count" to "12") } }
        val owned = player("GetOwnedGames", "include_appinfo" to "1", "include_played_free_games" to "1")
        val count = owned.int("game_count") ?: throw ServiceError("Steam 未返回游戏库，请检查个人资料及游戏详情权限")
        val recentResult = recent.await()
        val recentData = recentResult.getOrNull().fields()
        val games = owned["games"].items().map { it.fields() }
            .sortedByDescending { it.int("playtime_forever") ?: 0 }.take(18)
        val cards = games.take(8).mapNotNull {
            val id = it.int("appid") ?: return@mapNotNull null
            ResultCard(Kind.GAME, it.str("name").ifBlank { "Steam App $id" }, "Steam 游戏库", listing(id),
                "累计 ${it.int("playtime_forever") ?: 0} 分钟", cover(id))
        }
        fun gamesData(items: List<JsonObject>) = arr(items.map {
            obj("id" to it.int("appid"), "name" to it.str("name"),
                "minutes_total" to it.int("playtime_forever"), "minutes_recent" to it.int("playtime_2weeks"))
        })
        ToolResult("Steam 游戏库", obj("owned_count" to count, "games" to gamesData(games),
            "recent_count" to recentData.int("total_count"),
            "recent" to gamesData(recentData["games"].items().map { it.fields() }.take(12)),
            "recent_status" to if (recentData.int("total_count") == null) "未返回游玩记录，可能受隐私设置限制" else "已查询",
            "recent_error" to recentResult.exceptionOrNull()?.let(::serviceMessage),
            "profile_url" to "$profile/$steamId/games/"), cards, sensitive = true)
    }

    private fun money(price: JsonObject): String? {
        val currency = runCatching { Currency.getInstance(price.str("currency")) }.getOrNull() ?: return null
        val end = price.int("final") ?: return null
        val original = price.int("initial")
        val fraction = currency.defaultFractionDigits.coerceAtLeast(0)
        val amount = "${currency.currencyCode} ${BigDecimal.valueOf(end.toLong(), fraction).toPlainString()}"
        return if (original != null && original > end && original > 0)
            "$amount（-${(original - end) * 100L / original}%）" else amount
    }
}

fun clean(raw: String): String = raw.replace(Regex("<(?:br\\s*/?|/li|/p)>", RegexOption.IGNORE_CASE), " ")
    .replace(Regex("<[^>]+>"), "").replace("&amp;", "&").replace("&quot;", "\"")
    .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").trim()
