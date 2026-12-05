package ai.andmore.agent

import ai.andmore.auth.CHATGPT_NAME

import kotlinx.serialization.json.*

interface ModelSession {
    suspend fun next(onText: (String) -> Unit): List<FunctionCall>
    fun returnResults(results: List<Pair<FunctionCall, ToolResult>>)
}

interface Models {
    fun session(config: ModelConfig, system: String, messages: List<Message>, tools: List<Tool>): ModelSession
}

class StreamingModels(private val http: Http) : Models {
    override fun session(config: ModelConfig, system: String, messages: List<Message>, tools: List<Tool>): ModelSession {
        if (!config.ready) throw ServiceError("当前模型未配置，请在设置中填写 API Key、Base URL 和模型名")
        return when (config.provider) {
            CHATGPT_NAME -> ChatGptResponses(http, config, system, messages, tools)
            "Gemini" -> Gemini(http, config, system, messages, tools)
            else -> if (usesPublicResponses(config)) ChatGptResponses(http, config, system, messages, tools)
                else OpenAi(http, config, system, messages, tools)
        }
    }
}

private fun schema(tool: Tool) = obj("name" to tool.name, "description" to tool.description, "parameters" to tool.schema)

private class OpenAi(
    private val http: Http, private val config: ModelConfig, system: String, messages: List<Message>,
    tools: List<Tool>
) : ModelSession {
    private val transcript = (listOf(Message("system", system)) + messages).mapTo(mutableListOf()) { message ->
        val content = message.picture?.let {
            arr(listOf(obj("type" to "text", "text" to message.text),
                obj("type" to "image_url", "image_url" to obj("url" to "data:${it.mime};base64,${it.base64}"))))
        } ?: JsonPrimitive(message.text)
        obj("role" to message.role, "content" to content)
    }
    private val declarations = arr(tools.map { obj("type" to "function", "function" to schema(it)) })

    private data class Incoming(var id: String = "", var name: String = "", var args: String = "",
                                var extra: JsonElement? = null)

    override suspend fun next(onText: (String) -> Unit): List<FunctionCall> {
        val answer = StringBuilder()
        val calls = sortedMapOf<Int, Incoming>()
        var end = ""
        var received = false
        var usage: TokenUsage? = null
        var reportedModel = config.model
        var window: UsageWindow? = null
        val request = obj("model" to config.model, "messages" to arr(transcript), "stream" to true,
            "reasoning_effort" to config.reasoning.wire,
            "tools" to declarations.takeIf { it.isNotEmpty() },
            "tool_choice" to "auto".takeIf { declarations.isNotEmpty() },
            "stream_options" to obj("include_usage" to true).takeIf {
                config.requestUsage || runCatching { Http.endpoint(config.base).host == "api.openai.com" }.getOrDefault(false)
            })
        val base = config.base.trimEnd('/')
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        try {
            http.stream(Http.endpoint(url), request, mapOf("Authorization" to "Bearer ${config.key}"),
                onHeaders = { window = usageWindow(it) }) { event ->
                if (event == "[DONE]") return@stream
                val packet = jsonObject(event)
                packet.str("model").takeIf(String::isNotBlank)?.let { reportedModel = it }
                responseUsage(packet["usage"].fields())?.let { usage = it }
                if (packet["error"] != null) throw ServiceError("模型服务报告错误，请检查模型和额度")
                val choice = packet["choices"].items().firstOrNull().fields()
                if (choice.isEmpty()) return@stream
                received = true
                val delta = choice["delta"].fields()
                choice.str("finish_reason").takeIf(String::isNotBlank)?.let { end = it }
                delta.str("content").takeIf(String::isNotEmpty)?.let { answer.append(it); onText(it) }
                delta["tool_calls"].items().forEach { raw ->
                    val item = raw.fields()
                    val call = calls.getOrPut(item.int("index") ?: 0) { Incoming() }
                    call.id += item.str("id")
                    val function = item["function"].fields()
                    call.name += function.str("name")
                    call.args += function.str("arguments")
                    item["extra_content"]?.let { call.extra = it }
                }
            }
        } finally {
            config.onUsage(UsageEvent(reportedModel, usage, window))
        }
        if (!received || end.isBlank()) throw ServiceError("模型流式响应中断或为空，请重试")
        if (end in setOf("length", "content_filter"))
            throw ServiceError("模型提前结束回复（$end），请调整问题或模型")
        val callList = calls.values.mapIndexed { index, c ->
            val args = runCatching { jsonObject(c.args.ifBlank { "{}" }) }.getOrNull()
            FunctionCall(c.id.ifBlank { "andmore_${transcript.size}_$index" }, c.name, args ?: obj(), args != null)
        }
        if (callList.isNotEmpty()) {
            transcript += obj("role" to "assistant", "content" to answer.toString(),
                "tool_calls" to arr(callList.zip(calls.values).map { (call, raw) ->
                    obj("id" to call.id, "type" to "function", "extra_content" to raw.extra,
                        "function" to obj("name" to call.name, "arguments" to raw.args.ifBlank { "{}" }))
                }))
        }
        return callList
    }

    override fun returnResults(results: List<Pair<FunctionCall, ToolResult>>) {
        transcript += results.map { (call, result) ->
            obj("role" to "tool", "tool_call_id" to call.id, "content" to result.wire().toString())
        }
    }
}

private class Gemini(
    private val http: Http, private val config: ModelConfig, private val system: String, messages: List<Message>,
    tools: List<Tool>
) : ModelSession {
    private val transcript = messages.mapTo(mutableListOf()) { message ->
        val parts = listOfNotNull(obj("text" to message.text), message.picture?.let {
            obj("inlineData" to obj("mimeType" to it.mime, "data" to it.base64))
        })
        obj("role" to if (message.role == "assistant") "model" else "user", "parts" to arr(parts))
    }
    private val declarations = arr(tools.map(::schema))
    private val providerIds = mutableMapOf<String, String>()

    override suspend fun next(onText: (String) -> Unit): List<FunctionCall> {
        val parts = mutableListOf<JsonObject>()
        val calls = mutableListOf<FunctionCall>()
        var end = ""
        var usage: TokenUsage? = null
        var reportedModel = config.model
        val thinking = geminiThinking(config.model, config.reasoning)
        val request = obj("systemInstruction" to obj("parts" to arr(listOf(obj("text" to system)))),
            "contents" to arr(transcript),
            "generationConfig" to thinking?.let { obj("thinkingConfig" to it) },
            "tools" to arr(listOf(obj("functionDeclarations" to declarations))).takeIf { declarations.isNotEmpty() })
        val model = config.model.removePrefix("models/")
        if (!model.matches(Regex("[A-Za-z0-9._-]+"))) throw ServiceError("Gemini 模型名称无效")
        val url = Http.endpoint("${config.base.trimEnd('/')}/models/$model:streamGenerateContent", "alt" to "sse")
        try {
            http.stream(url, request, mapOf("x-goog-api-key" to config.key)) { event ->
                val packet = jsonObject(event)
                packet.str("modelVersion").takeIf(String::isNotBlank)?.let { reportedModel = it }
                geminiUsage(packet["usageMetadata"].fields())?.let { usage = it }
                if (packet["error"] != null || packet["promptFeedback"].fields().str("blockReason").isNotBlank())
                    throw ServiceError("Gemini 未能处理该请求，请检查模型、额度或内容")
                val candidate = packet["candidates"].items().firstOrNull().fields()
                candidate.str("finishReason").takeIf(String::isNotBlank)?.let { end = it }
                candidate["content"].fields()["parts"].items().forEach { raw ->
                    val part = raw.fields()
                    parts += part // 保留原始 Part 及 thoughtSignature，后续工具回合原样提交。
                    if (part.bool("thought") != true) part.str("text").takeIf(String::isNotEmpty)?.let(onText)
                    (part["functionCall"] as? JsonObject)?.let { f ->
                        val id = "gemini_${transcript.size}_${calls.size}"
                        f.str("id").takeIf(String::isNotBlank)?.let { providerIds[id] = it }
                        calls += FunctionCall(id, f.str("name"), f["args"].fields())
                    }
                }
            }
        } finally {
            config.onUsage(UsageEvent(reportedModel, usage))
        }
        if (end != "STOP" || parts.isEmpty()) throw ServiceError("Gemini 流式响应未正常完成（${end.ifBlank { "中断" }}）")
        if (calls.isNotEmpty()) transcript += obj("role" to "model", "parts" to arr(parts))
        return calls
    }

    override fun returnResults(results: List<Pair<FunctionCall, ToolResult>>) {
        transcript += obj("role" to "user", "parts" to arr(results.map { (call, result) ->
            obj("functionResponse" to obj("name" to call.name, "id" to providerIds.remove(call.id),
                "response" to result.wire()))
        }))
    }
}
