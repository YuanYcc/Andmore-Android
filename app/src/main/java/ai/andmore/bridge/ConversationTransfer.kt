package ai.andmore.bridge

import ai.andmore.agent.ServiceError
import ai.andmore.agent.json
import ai.andmore.store.Conversation
import ai.andmore.store.Turn
import kotlinx.serialization.Serializable

private const val exchangeFormat = "andmore.conversation.v1"
internal const val exchangeLimit = 2 * 1024 * 1024

@Serializable
private data class ExchangedTurn(val role: String, val text: String)

@Serializable
private data class ExchangedChat(val format: String, val title: String, val updated: Long,
                                 val messages: List<ExchangedTurn>)

internal fun Conversation.toExchange(): String {
    val safe = turns.asSequence().filter {
        it.role in setOf("user", "assistant") && !it.historyProtected && it.text.isNotBlank() &&
            it.text !in setOf("敏感输入已省略", "敏感结果已省略")
    }.map { ExchangedTurn(it.role, it.text.take(8000)) }.toList().takeLast(120)
    if (safe.isEmpty()) throw ServiceError("此对话没有可导出的文字")
    return json.encodeToString(ExchangedChat(exchangeFormat, title.take(120), updated, safe)).also {
        if (it.toByteArray(Charsets.UTF_8).size > exchangeLimit) throw ServiceError("对话文件超过 2 MB")
    }
}

internal fun parseExchange(input: String): Conversation {
    val record = runCatching { json.decodeFromString<ExchangedChat>(input.removePrefix("\uFEFF")) }.getOrNull()
        ?: throw ServiceError("文件不是支持的 Andmore 对话格式")
    if (record.format != exchangeFormat || record.messages.size !in 1..200 || record.title.length > 240 ||
        record.messages.any { it.role !in setOf("user", "assistant") || it.text.isBlank() ||
            it.text.codePointCount(0, it.text.length) > 8000 })
        throw ServiceError("对话版本或内容格式无效")
    return Conversation(turns = record.messages.map { Turn(role = it.role, text = it.text) },
        updated = System.currentTimeMillis(), savedTitle = record.title.trim().take(60).ifBlank { "导入的对话" })
}
