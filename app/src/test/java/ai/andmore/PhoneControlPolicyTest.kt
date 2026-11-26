package ai.andmore

import ai.andmore.control.ControlFailure
import ai.andmore.control.ControlIssue
import ai.andmore.control.ControlPolicy
import org.junit.Assert.*
import org.junit.Test

class PhoneControlPolicyTest {
    @Test
    fun windowGuardRejectsAnotherAppAndExpiredWindow() {
        assertTrue(ControlPolicy.usesTargetWindow("settings", "settings", null, 4))
        assertTrue(ControlPolicy.usesTargetWindow("settings", "settings", 4, 4))
        assertFalse(ControlPolicy.usesTargetWindow("settings", "other", 4, 4))
        assertFalse(ControlPolicy.usesTargetWindow("settings", "settings", 3, 4))
        assertFalse(ControlPolicy.usesTargetWindow("settings", null, null, 4))
    }

    @Test
    fun protectedFieldsAndPaymentsStayManualEvenWithSendConsent() {
        assertTrue(ControlPolicy.protectedField("账号", password = true))
        assertTrue(ControlPolicy.protectedField("输入验证码", password = false))
        assertTrue(ControlPolicy.protectedField("One-time code", password = false))
        assertFalse(ControlPolicy.protectedField("搜索设置", password = false))
        for (label in listOf("立即付款", "支付确认", "结算", "Place order", "Checkout", "清除数据")) {
            assertEquals("protected_action", assertThrows(ControlFailure::class.java) {
                ControlPolicy.checkAction(label, sendAllowed = true)
            }.stage)
        }
    }

    @Test
    fun sendingNeedsThisSessionsConsentAndIdCarriesSafeStage() {
        for (label in listOf("发送", "发送消息", "Submit", "Send message", "确认发送！")) {
            assertEquals("send_consent", assertThrows(ControlFailure::class.java) {
                ControlPolicy.checkAction(label, sendAllowed = false)
            }.stage)
            ControlPolicy.checkAction(label, sendAllowed = true)
        }
        ControlPolicy.checkAction("关于手机", sendAllowed = false)
        val first = ControlIssue.create("target_changed", "窗口已变")
        val second = ControlIssue.create("target_changed", "窗口已变")
        assertTrue(first.id.matches(Regex("AM-TARGET-CHANGED-[0-9A-F]{8}")))
        assertNotEquals(first.id, second.id)
        assertFalse(first.id.contains(first.reason))
    }
}
