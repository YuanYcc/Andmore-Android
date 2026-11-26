package ai.andmore.control

import ai.andmore.agent.ServiceError
import kotlinx.serialization.Serializable
import java.util.Locale
import java.util.UUID

@Serializable
data class ControlIssue(val id: String, val stage: String, val reason: String, val timestamp: Long) {
    companion object {
        internal fun create(stage: String, reason: String) = ControlIssue(
            "AM-${stage.uppercase(Locale.ROOT).replace('_', '-')}-" +
                UUID.randomUUID().toString().replace("-", "").take(8).uppercase(Locale.ROOT),
            stage, reason, System.currentTimeMillis()
        )
    }
}

internal class ControlFailure(val stage: String, reason: String) : ServiceError(reason)

internal object ControlPolicy {
    private val protected = Regex(
        """密码|验证码|支付口令|付款码|恢复密钥|助记词|银行卡号|password|passcode|verification code|recovery phrase|one[- ]time code""",
        RegexOption.IGNORE_CASE
    )
    private val irreversible = Regex(
        """付款|支付|结算|下单|转账|确认购买|立即购买|删除账号|清除数据|授权登录|pay now|checkout|place order|transfer money|buy now|delete account|erase data|sign in|log in""",
        RegexOption.IGNORE_CASE
    )
    private val submit = Regex(
        """^(?:(?:发送|发出|提交|发布|发表|确认发送|回复|立刻发送|立即发送).*|(?:send|submit|post|publish|reply)(\b.*)?)$""",
        RegexOption.IGNORE_CASE
    )
    private val compactLabel = Regex("""[\s:：!！.。…]+""")

    fun protectedField(label: String, password: Boolean) = password || protected.containsMatchIn(label)

    fun checkAction(label: String, sendAllowed: Boolean) {
        if (irreversible.containsMatchIn(label) || protectedField(label, false))
            throw ControlFailure("protected_action", "系统保护或敏感操作需要在目标应用内手动确认")
        val clean = label.trim().trimEnd { compactLabel.matches(it.toString()) }
        if (!sendAllowed && submit.matches(clean))
            throw ControlFailure("send_consent", "本次未授权发送或发布，请在目标应用确认")
    }

    fun usesTargetWindow(target: String, active: String?, expectedWindow: Int?, activeWindow: Int) =
        target == active && (expectedWindow == null || expectedWindow == activeWindow)
}
