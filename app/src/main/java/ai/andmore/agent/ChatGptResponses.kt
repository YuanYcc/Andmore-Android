package ai.andmore.agent

import ai.andmore.auth.ReconnectChatGpt
import ai.andmore.auth.CHATGPT_NAME
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class ChatGptResponses(
    private val http: Http, private val config: ModelConfig, private val system: String,
    messages: List<Message>, tools: List<Tool>
) : ModelSession {
    private val subscription = config.provider == CHATGPT_NAME
    private val service = if (subscription) "ChatGPT" else "模型服务"
    private val transcript = messages.mapTo(mutableListOf()) { message ->
        val content = message.picture?.let { picture ->
            arr(listOf(obj("type" to "input_text", "text" to message.text),
                obj("type" to "input_image", "detail" to "auto",
                    "image_url" to "data:${picture.mime};base64,${picture.base64}")))
        } ?: JsonPrimitive(message.text)
        obj("role" to message.role, "content" to content)
    }
    // 订阅预览接口要求本地函数在 namespace 内声明。
    private val declarations = tools.takeIf { it.isNotEmpty() }?.map {
        obj("type" to "function", "name" to it.name, "description" to it.description,
            "parameters" to it.schema, "strict" to false)
    }?.let { functions ->
        if (subscription) arr(listOf(obj("type" to "namespace", "name" to "andmore",
            "description" to "Andmore AI 本机和已配置服务工具", "tools" to arr(functions))))
        else arr(functions)
    }

    override suspend fun next(onText: (String) -> Unit): List<FunctionCall> {
        val accessToken = if (subscription) config.accessToken?.invoke() ?: throw ReconnectChatGpt() else config.key
        var completed: JsonObject? = null
        var emitted = false
        var usage: TokenUsage? = null
        val base = config.base.trimEnd('/').removeSuffix("/chat/completions")
        val url = Http.endpoint(if (base.endsWith("/responses")) base else "$base/responses")
        val request = obj("model" to config.model, "instructions" to system, "input" to arr(transcript),
            "stream" to true, "store" to false, "tools" to declarations,
            "reasoning" to config.reasoning.wire?.let { obj("effort" to it) },
            "include" to arr(listOf(JsonPrimitive("reasoning.encrypted_content"))))
        try {
            http.stream(url, request, mapOf("Authorization" to "Bearer $accessToken")) { event ->
                if (event == "[DONE]") return@stream
                val message = jsonObject(event)
                responseUsage(message["response"].fields()["usage"].fields())?.let { usage = it }
                when (message.str("type")) {
                    "response.output_text.delta", "response.refusal.delta" -> {
                        val delta = message.str("delta")
                        if (delta.isNotEmpty()) { emitted = true; onText(delta) }
                    }
                    "response.completed" -> completed = message["response"].fields()
                    "response.failed", "response.incomplete", "error" -> {
                        val response = message["response"].fields()
                        val code = response["error"].fields().str("code").ifBlank { message.str("code") }
                        val reason = response["incomplete_details"].fields().str("reason")
                        throw ServiceError(when {
                            code == "subscription_sharing_user_not_eligible" -> "当前账号或工作区没有 ChatGPT 套餐调用权限"
                            code.contains("rate_limit") || code.contains("usage_limit") -> "${service}达到使用限制，请检查配额"
                            reason == "content_filter" -> "${service}未能完成该内容的回复"
                            else -> "${service}未完成回复，请检查模型、权限和思考强度"
                        })
                    }
                }
            }
        } catch (e: HttpStatus) {
            if (!subscription) throw e
            throw when (e.code) {
                401 -> ReconnectChatGpt()
                403 -> ServiceError("ChatGPT 未授权该请求，请检查套餐、工作区和模型权限")
                429 -> ServiceError("ChatGPT 请求受限，请在 ChatGPT 设置中查看用量")
                else -> e
            }
        }
        finally {
            config.onUsage(UsageEvent(completed?.str("model").orEmpty().ifBlank { config.model }, usage))
        }
        val response = completed ?: throw ServiceError("${service}流式响应中断，请重试")
        if (response.str("status") != "completed") throw ServiceError("${service}没有返回完整回复")
        val output = response["output"].items().map { it.fields() }
        if (!emitted) output.asSequence().filter { it.str("type") == "message" }
            .flatMap { it["content"].items().asSequence() }.map { it.fields() }
            .forEach { part -> part.str("text").ifBlank { part.str("refusal") }.takeIf(String::isNotBlank)?.let(onText) }

        val calls = output.filter { it.str("type") == "function_call" }.map { call ->
            val id = call.str("call_id").ifBlank { throw ServiceError("${service}工具调用缺少编号") }
            val args = runCatching { jsonObject(call.str("arguments")) }.getOrNull()
            FunctionCall(id, call.str("name").removePrefix("andmore."), args ?: obj(), args != null)
        }
        if (calls.map { it.id }.distinct().size != calls.size) throw ServiceError("${service}返回了重复的工具调用")
        // store=false 时在下一轮发送原始输出项目，包括函数调用和加密推理上下文。
        if (calls.isNotEmpty()) transcript += output
        if (calls.isEmpty() && output.none { it.str("type") == "message" } && !emitted)
            throw ServiceError("${service}没有返回可读回复")
        return calls
    }

    override fun returnResults(results: List<Pair<FunctionCall, ToolResult>>) {
        transcript += results.map { (call, result) ->
            obj("type" to "function_call_output", "call_id" to call.id, "output" to result.wire().toString())
        }
    }
}
