package ai.andmore.agent

import ai.andmore.agent.ReasoningEffort.*
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

private val datedModel = Regex("-[0-9]{4}-[0-9]{2}-[0-9]{2}$")
private val standard = listOf(LOW, MEDIUM, HIGH)
private val extended = standard + listOf(XHIGH, MAX)

private fun modelId(model: String) = model.substringAfterLast('/').lowercase().replace(datedModel, "")

// 部分兼容服务和订阅目录声明模型档位。空列表代表服务明确没有可选档位。
internal fun declaredReasoning(model: JsonObject): List<ReasoningEffort>? {
    val names = listOf("supported_reasoning_levels", "supported_reasoning_efforts", "reasoning_efforts")
    val levels = names.firstNotNullOfOrNull { model[it] as? JsonArray } ?: return null
    val wires = levels.map { it.fields().str("effort").ifBlank { it.text() }.trim().lowercase() }.toSet()
    return ReasoningEffort.entries.filter { it.wire in wires }
}

internal fun reasoningOptions(provider: String, model: String, declared: List<ReasoningEffort>? = null): List<ReasoningEffort> {
    val name = modelId(model)
    val available = if (provider == "Gemini") when (name) {
        "gemini-2.5-pro", "gemini-3.1-pro-preview", "gemini-3.5-flash", "gemini-3.8-flash",
        "gemini-4-argon", "gemini-4-carbon" -> standard
        "gemini-2.5-flash", "gemini-2.5-flash-lite" -> listOf(NONE) + standard
        "gemini-3-pro-preview" -> listOf(LOW, HIGH)
        "gemini-3-flash-preview", "gemini-3.1-flash-lite", "gemini-3.5-flash-lite", "gemini-3.6-flash" ->
            listOf(MINIMAL) + standard
        "gemini-4-neon", "gemini-4-hydrogen" -> standard + XHIGH
        else -> emptyList()
    }.let { supported -> declared?.let { supported.filter(it::contains) } ?: supported }
    else declared ?: when (name) {
        "gpt-6.1-sol", "gpt-6.1-astra", "gpt-6.1-terra", "gpt-6.2-sol", "gpt-6.2-astra" -> extended
        "gpt-6-luna", "gpt-6-sol" -> listOf(NONE) + extended
        "gpt-5.2-codex", "gpt-5.3-codex" -> standard + XHIGH
        "gpt-5.2", "gpt-5.4", "gpt-5.4-mini", "gpt-5.5" ->
            listOf(NONE) + standard + XHIGH
        "gpt-5", "gpt-5-mini", "gpt-5-nano" -> listOf(MINIMAL) + standard
        "gpt-5.1" -> listOf(NONE) + standard
        "o1", "o3", "o3-mini", "o4-mini" -> standard
        else -> emptyList()
    }
    return listOf(DEFAULT) + available.filterNot { it == DEFAULT }.distinct()
}

internal fun usesPublicResponses(config: ModelConfig): Boolean {
    val address = Http.endpoint(config.base)
    return address.pathSegments.lastOrNull { it.isNotEmpty() } == "responses" ||
        address.host == "api.openai.com" && modelId(config.model) in
        setOf("gpt-6.1-sol", "gpt-6.1-astra", "gpt-6-luna", "gpt-5.2-codex", "gpt-5.3-codex")
}

internal fun geminiThinking(model: String, effort: ReasoningEffort): JsonObject? {
    val wire = effort.wire ?: return null
    if (effort !in reasoningOptions("Gemini", model)) return null
    return if (modelId(model).startsWith("gemini-2.5-")) {
        val budget = when (effort) {
            NONE -> 0
            LOW -> 1024
            MEDIUM -> 4096
            HIGH -> 8192
            else -> return null
        }
        obj("thinkingBudget" to budget)
    } else obj("thinkingLevel" to wire.uppercase())
}
