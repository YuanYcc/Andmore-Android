package ai.andmore.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal
import java.math.RoundingMode

data class TokenUsage(val input: Long, val output: Long, val cached: Long = 0, val cacheWrites: Long = 0)
data class UsageWindow(val tokens: Long, val reset: String?)
data class UsageEvent(val model: String, val usage: TokenUsage?, val window: UsageWindow? = null)

@Serializable
data class UsageSummary(val calls: Int, val observed: Int, val usd: String?, val tokensRemaining: Long? = null,
                        val reset: String? = null, val input: Long? = null, val output: Long? = null) {
    fun label(): String {
        val estimate = usd?.let { "本次 API 用量等值 US\$$it" } ?: "本次 API 用量等值不可估算"
        val remaining = tokensRemaining?.let { n ->
            " · 模型速率窗口剩余 $n Token" + (reset?.let { "，$it 后重置" } ?: "")
        }.orEmpty()
        val tokens = if (input != null && output != null) " · 输入 $input / 输出 $output Token" else ""
        return estimate + tokens + remaining
    }
}

class UsageMeter {
    private val events = mutableListOf<UsageEvent>()

    @Synchronized
    fun record(event: UsageEvent) { events += event }

    @Synchronized
    fun summary(): UsageSummary? {
        if (events.isEmpty()) return null
        val breakdown = events.map { event -> event.usage?.let { estimateUsd(event.model, it) } }
        val total = if (breakdown.any { it == null }) null
            else breakdown.filterNotNull().fold(BigDecimal.ZERO, BigDecimal::add)
                .setScale(8, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        val last = events.last().window.takeIf { events.distinctBy { it.model }.size == 1 }
        val reported = events.mapNotNull { it.usage }
        val complete = reported.size == events.size
        return UsageSummary(events.size, reported.size, total, last?.tokens, last?.reset,
            reported.sumOf { it.input }.takeIf { complete }, reported.sumOf { it.output }.takeIf { complete })
    }
}

private fun JsonObject.counter(key: String): Long? = str(key).toLongOrNull()?.takeIf { it in 0..100_000_000 }

internal fun responseUsage(raw: JsonObject): TokenUsage? {
    val input = raw.counter("input_tokens") ?: raw.counter("prompt_tokens") ?: return null
    val output = raw.counter("output_tokens") ?: raw.counter("completion_tokens") ?: return null
    val details = (raw["input_tokens_details"] ?: raw["prompt_tokens_details"]).fields()
    return TokenUsage(input, output, details.counter("cached_tokens") ?: 0,
        details.counter("cache_write_tokens") ?: details.counter("cache_creation_input_tokens") ?: 0)
}

internal fun geminiUsage(raw: JsonObject): TokenUsage? {
    val input = raw.counter("promptTokenCount") ?: return null
    val candidates = raw.counter("candidatesTokenCount") ?: raw.counter("totalTokenCount")?.let {
        (it - input - (raw.counter("thoughtsTokenCount") ?: 0) - (raw.counter("toolUsePromptTokenCount") ?: 0))
            .takeIf { count -> count >= 0 }
    } ?: return null
    return TokenUsage(input + (raw.counter("toolUsePromptTokenCount") ?: 0),
        candidates + (raw.counter("thoughtsTokenCount") ?: 0), raw.counter("cachedContentTokenCount") ?: 0)
}

internal fun usageWindow(headers: okhttp3.Headers): UsageWindow? {
    val remaining = headers["x-ratelimit-remaining-tokens"]?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
    val reset = headers["x-ratelimit-reset-tokens"]?.takeIf { it.matches(Regex("[0-9.dhms]{1,25}")) }
    return UsageWindow(remaining, reset)
}

private data class Price(val input: String, val cached: String, val output: String, val writes: String? = null)

// 官方标准 API 价格快照，单位为美元 / 百万 Token。中转站实扣可能不同。
private val publicPrices = mapOf(
    "gpt-6-luna" to Price("0.10", "0.01", "0.50", "0.125"),
    "gpt-6.2-sol" to Price("2", "0.1", "10", "2.5"),
    "gpt-6.2-astra" to Price("8", "0.4", "40", "10"),
    "gpt-4o-mini" to Price("0.15", "0.075", "0.60"),
    "gemini-2.5-flash" to Price("0.30", "0.03", "2.50")
)

internal fun estimateUsd(model: String, usage: TokenUsage): BigDecimal? {
    val key = model.removePrefix("models/").replace(Regex("-[0-9]{4}-[0-9]{2}-[0-9]{2}$"), "")
    val price = publicPrices[key] ?: return null
    if (usage.cached + usage.cacheWrites > usage.input) return null
    val writePrice = price.writes ?: "0".takeIf { usage.cacheWrites == 0L } ?: return null
    val longContext = key.startsWith("gpt-6") && usage.input > 272_000
    val inputFactor = if (longContext) BigDecimal("2") else BigDecimal.ONE
    val outputFactor = if (longContext) BigDecimal("1.5") else BigDecimal.ONE
    fun rate(tokens: Long, price: String) = BigDecimal.valueOf(tokens) * BigDecimal(price)
    val input = rate(usage.input - usage.cached - usage.cacheWrites, price.input) +
        rate(usage.cached, price.cached) + rate(usage.cacheWrites, writePrice)
    return (input * inputFactor + rate(usage.output, price.output) * outputFactor).movePointLeft(6)
}

fun incompleteLine(task: String): String =
    "本次任务${task.lineSequence().firstOrNull().orEmpty().trim().take(90).ifBlank { "当前请求" }}未能完成，请手动完成"
