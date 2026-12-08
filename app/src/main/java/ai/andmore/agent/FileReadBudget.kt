package ai.andmore.agent

import kotlinx.serialization.json.JsonObject

internal val fileReadTools = setOf("read_shared_text", "read_user_document")
internal const val localReadBytes = "_andmore_read_bytes"
internal const val fileReadBudgetExhausted = "当前模型的上下文余量不足，无法继续读取。可在新对话中接着处理剩余内容。"

private val snapshotSuffix = Regex("-[0-9]{4}-[0-9]{2}-[0-9]{2}$")

internal fun modelInputLimit(model: String): Long? {
    val name = model.substringAfterLast('/').lowercase().replace(snapshotSuffix, "")
    return when (name) {
        "gpt-6.2-sol", "gpt-6.2-astra", "gpt-6-luna", "gpt-5.5", "gpt-5.4" -> 922_000
        "gpt-5.2", "gpt-5.2-codex", "gpt-5.4-mini", "gpt-5", "gpt-5-mini", "gpt-5-nano" -> 272_000
        "gpt-4o", "gpt-4o-mini" -> 111_616
        "gemini-2.5-pro", "gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-3-pro-preview",
        "gemini-3-flash-preview", "gemini-3.1-pro-preview", "gemini-3.1-flash-lite",
        "gemini-3.5-flash", "gemini-3.6-flash", "gemini-3.8-flash" -> 1_048_576
        else -> null
    }
}

internal class FileReadBudget(inputLimit: Long, private var usedTokens: Long) {
    // 按 UTF-8 大小近似换算，预留上下文给工具封装和不同文本的分词差异。
    private val target = inputLimit * 7 / 8

    fun beginToolRound(usage: TokenUsage?, estimatedOutput: Long) {
        usedTokens = if (usage != null && usage.input > 0) usage.input + usage.output
        else usedTokens + estimatedOutput
    }

    fun bytesPerRead(pendingReads: Int): Int =
        ((target - usedTokens).coerceAtLeast(0) * 5 / 2 / pendingReads).toInt()

    fun add(result: ToolResult) {
        usedTokens += estimateTextTokens(result.data.toString()) + result.cards.size * 100L + 64
    }
}

internal fun estimateTextTokens(text: String): Long = (text.toByteArray().size * 2L + 4) / 5

internal fun JsonObject.fileReadLimit(configuredBytes: Int): Int {
    val limit = minOf(configuredBytes, int(localReadBytes) ?: configuredBytes)
    if (limit < 4) throw ServiceError(fileReadBudgetExhausted)
    return limit
}
