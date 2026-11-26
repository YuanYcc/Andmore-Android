package ai.andmore.control

import ai.andmore.agent.ToolResult
import ai.andmore.agent.bool
import ai.andmore.agent.fields
import ai.andmore.agent.int
import ai.andmore.agent.items
import ai.andmore.agent.obj
import ai.andmore.agent.str
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

internal const val checkButton = "验证点击"
internal const val checkedMessage = "点击已验证"
internal const val checkText = "Andmore 自检文本"

internal suspend fun verifyPhoneControls(run: suspend (String, JsonObject) -> ToolResult) {
    suspend fun tool(name: String, args: JsonObject = obj()): ToolResult {
        val result = run(name, args)
        if (result.error != null) throw ControlFailure("self_check", result.error)
        return result
    }
    suspend fun rows() = tool("inspect_phone").data["nodes"].items().map { it.fields() }
    val button = withTimeoutOrNull(3_500) {
        var candidate: Int? = null
        while (candidate == null) {
            candidate = rows().firstOrNull { it.bool("clickable") == true && it.str("label") == checkButton }?.int("id")
            if (candidate == null) delay(160)
        }
        candidate
    } ?: throw ControlFailure("self_check_window", "未找到本机自检控件")
    tool("click_phone_node", obj("id" to button))
    val afterClick = rows()
    if (afterClick.none { it.str("label") == checkedMessage })
        throw ControlFailure("self_check_click", "自检未能确认按钮触发结果")
    val field = afterClick.singleOrNull { it.bool("editable") == true }?.int("id")
        ?: throw ControlFailure("self_check_text", "未能唯一识别自检输入框")
    tool("type_phone_text", obj("id" to field, "text" to checkText))
    if (rows().none { it.bool("editable") == true && checkText in it.str("label") })
        throw ControlFailure("self_check_text", "自检未能回读写入的文字")
}
