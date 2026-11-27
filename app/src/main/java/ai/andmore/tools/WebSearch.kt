package ai.andmore.tools

import ai.andmore.agent.*
import ai.andmore.store.Preferences
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class SearchProvider(val label: String, val keyId: String, val defaultAddress: String) {
    BRAVE("Brave Search", "brave", "https://api.search.brave.com/res/v1/web/search"),
    PARALLEL("Parallel AI", "parallel_search", "https://api.parallel.ai/v1/search");

    val other get() = if (this == BRAVE) PARALLEL else BRAVE
}

fun Preferences.searchAddress(provider: SearchProvider): String =
    if (provider == SearchProvider.BRAVE) searchBase else parallelSearchBase

data class SearchConnection(val provider: SearchProvider, val key: String, val address: String) {
    val configured get() = key.isNotBlank() && address.isNotBlank()
}

data class SearchResults(
    val provider: SearchProvider, val cards: List<ResultCard>,
    val fallbackFrom: SearchProvider? = null, val fallbackReason: String? = null
) {
    fun metadata(query: String) = obj("query" to query, "provider" to provider.label,
        "fallback_from" to fallbackFrom?.label, "fallback_reason" to fallbackReason)
}

class WebSearch(private val http: Http, private val primary: SearchConnection, private val backup: SearchConnection? = null) {
    val configured get() = primary.configured || backup?.configured == true

    suspend fun search(query: String, freshness: String? = null, scope: String? = null): SearchResults {
        val term = query.trim()
        if (term.isBlank() && scope == null) throw ServiceError("请提供搜索词")
        val first = serviceAttempt { execute(primary, term, freshness, scope) }
        first.getOrNull()?.let { return SearchResults(primary.provider, it) }
        val failure = serviceMessage(first.exceptionOrNull()!!)
        val fallback = backup?.takeIf { it.configured }
            ?: throw ServiceError("${primary.provider.label} · $failure")
        return serviceAttempt { execute(fallback, term, freshness, scope) }.fold(
            onSuccess = { SearchResults(fallback.provider, it, primary.provider, failure) },
            onFailure = { throw ServiceError("${primary.provider.label} · $failure；${fallback.provider.label} · ${serviceMessage(it)}") }
        )
    }

    private suspend fun execute(connection: SearchConnection, query: String, freshness: String?, scope: String?): List<ResultCard> {
        if (!connection.configured) throw ServiceError("未配置 API Key 或 HTTPS 搜索地址")
        // 每个供应商单独限时，让备用请求可以在 Agent 的总超时前执行。
        return withTimeoutOrNull(9_000) {
            when (connection.provider) {
                SearchProvider.BRAVE -> brave(connection, query, freshness, scope)
                SearchProvider.PARALLEL -> parallel(connection, query, freshness, scope)
            }
        } ?: throw ServiceError("搜索请求超时")
    }

    private suspend fun brave(connection: SearchConnection, query: String, freshness: String?, scope: String?): List<ResultCard> {
        val term = if (scope == null) query else "site:$scope $query".trim()
        val raw = http.get(connection.address, "q" to term, "count" to "8", "freshness" to freshness,
            "text_decorations" to "0", headers = mapOf("X-Subscription-Token" to connection.key, "Accept" to "application/json"))
        val web = raw["web"]
        if (web == null && raw["query"] != null) return emptyList()
        val rows = web.fields()["results"] as? JsonArray
            ?: throw ServiceError("响应格式与 Brave Search 不兼容")
        return cards(rows, connection.provider, "age") { clean(it.str("description")) }
    }

    private suspend fun parallel(connection: SearchConnection, query: String, freshness: String?, scope: String?): List<ResultCard> {
        val today = LocalDate.now(ZoneOffset.UTC)
        val after = when (freshness) {
            "pd" -> today.minusDays(1)
            "pw" -> today.minusWeeks(1)
            "pm" -> today.minusMonths(1)
            "py" -> today.minusYears(1)
            else -> null
        }
        val policy = obj("after_date" to after?.toString(), "include_domains" to scope?.let { arr(listOf(JsonPrimitive(it))) })
        val body = obj("search_queries" to arr(listOf(JsonPrimitive(query.ifBlank { scope.orEmpty() }.take(200)))),
            "objective" to query.takeIf(String::isNotBlank)?.let { "Find relevant public web sources for: $it" },
            "mode" to "fast", "max_chars_total" to 4000,
            "advanced_settings" to obj("max_results" to 8, "source_policy" to policy.takeIf { it.isNotEmpty() }))
        val raw = http.post(connection.address, body, mapOf("x-api-key" to connection.key, "Accept" to "application/json"))
        val rows = raw["results"] as? JsonArray ?: throw ServiceError("响应格式与 Parallel Search v1 不兼容")
        return cards(rows, connection.provider, "publish_date") { row ->
            row["excerpts"].items().asSequence().map { clean(it.text()) }.filter(String::isNotBlank).take(3).joinToString(" ")
        }
    }

    private fun cards(rows: JsonArray, provider: SearchProvider, date: String,
                      description: (JsonObject) -> String): List<ResultCard> {
        val values = rows.mapNotNull { item ->
            val doc = item.fields()
            val url = runCatching { Http.endpoint(doc.str("url")).toString() }.getOrNull() ?: return@mapNotNull null
            val title = clean(doc.str("title")).take(250).takeIf(String::isNotBlank) ?: return@mapNotNull null
            ResultCard(Kind.WEB, title, provider.label, url, doc.str(date), detail = description(doc).take(350))
        }.distinctBy { it.url }.take(8)
        if (rows.isNotEmpty() && values.isEmpty()) throw ServiceError("响应未包含有效的 HTTPS 搜索结果")
        return values
    }
}
