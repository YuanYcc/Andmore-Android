package ai.andmore

import ai.andmore.agent.*
import ai.andmore.automation.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AutomationUsageTest {
    private val message = IncomingMessage("notice", "android-key", "com.tencent.mm", "小林", "订单 ABC，晚上九点见", 1)

    @Test
    fun notificationRebindStopsOnCallbackOrWhenPermissionIsUnavailable() = runTest {
        val windows = mutableListOf<Long>()
        var attempts = 0
        assertTrue(reconnectNotificationListener({ true }, { attempts++ }) {
            windows += it
            attempts == 2
        })
        assertEquals(listOf(1_000L, 2_500L), windows)
        assertEquals(2, attempts)

        attempts = 0
        assertFalse(reconnectNotificationListener({ attempts == 0 }, { attempts++ }) { false })
        assertEquals(1, attempts)

        attempts = 0
        assertFalse(reconnectNotificationListener({ true }, { attempts++ }) { false })
        assertEquals(3, attempts)
    }

    @Test
    fun notificationRebindResetsAStaleBindingAndDoesNotResetAHealthyOne() = runTest {
        val attempts = mutableListOf<Boolean>()
        assertTrue(reconnectNotificationListener({ true }, { attempts += it }) { true })
        assertEquals(listOf(false), attempts)

        attempts.clear()
        assertTrue(reconnectNotificationListener({ true }, { attempts += it }) { attempts.last() })
        assertEquals(listOf(false, false, true), attempts)

        attempts.clear()
        assertTrue(reconnectNotificationListener({ true }, { attempts += it }, resetNow = true) {
            attempts.size == 2
        })
        assertEquals(listOf(true, false), attempts)

        attempts.clear()
        assertFalse(reconnectNotificationListener({ false }, { attempts += it }, resetNow = true) { true })
        assertTrue(attempts.isEmpty())
    }

    @Test
    fun countdownUsesPendingDeadlineAndTraceSurvivesSerialization() {
        val state = AutomationState(
            settings = AutomationSettings(enabled = true, apps = setOf(message.pkg)),
            queue = listOf(message.copy(approveAt = 61_000L)))
        assertEquals(60L, state.secondsUntilTriage(1_000L))
        assertEquals(1L, state.secondsUntilTriage(60_001L))
        assertEquals(0L, state.secondsUntilTriage(61_001L))
        assertNull(state.copy(queue = emptyList()).secondsUntilTriage(1_000L))
        val traced = (1..101).fold(state) { current, index ->
            current.withTrace(AutomationTrace("状态", "第 $index 条", timestamp = index.toLong()))
        }
        val restored = json.decodeFromString<AutomationState>(json.encodeToString(AutomationState.serializer(), traced))
        assertEquals(100, restored.traces.size)
        assertEquals("第 101 条", restored.traces.first().text)
        assertFalse(restored.traces.any { it.text.contains(message.body) })
    }

    @Test
    fun automaticMessagesShareTheBatchDeadlineAndUseNewIntervalForNextBatch() {
        val old = json.decodeFromString<AutomationSettings>("""{"review":true}""")
        val start = 60_000L
        val deadline = start + 5 * 60_000L
        assertEquals(deadline, old.inboxDeadline(start, emptyList()))
        val pending = listOf(message.copy(receivedAt = start, approveAt = deadline))
        val custom = old.copy(triageIntervalMinutes = 10)
        assertEquals(deadline, custom.inboxDeadline(start + 60_000, pending))
        assertEquals(deadline + 10 * 60_000L, custom.inboxDeadline(deadline, pending))
        assertEquals(deadline, custom.inboxDeadline(start + 60_000, pending.map { it.copy(edited = true) }))
    }

    @Test
    fun upgradesOldConfirmationQueueAndSchedulesUnlistedSenderAutomatically() {
        val settings = json.decodeFromString<AutomationSettings>(
            """{"enabled":true,"apps":["com.tencent.mm"],"contacts":"小林","review":true,"triageIntervalMinutes":1}"""
        )
        val time = 1_000L
        val waiting = message.copy(receivedAt = time, sender = "新联系人")
        val alreadyScheduled = message.copy(id = "existing", receivedAt = time, edited = true, approveAt = time + 5)
        val expired = message.copy(id = "expired", receivedAt = time - notificationRetentionMs - 1)
        val state = AutomationState(settings, queue = listOf(waiting, alreadyScheduled, expired))
        val scheduled = state.schedulePendingInbox(time)
        assertEquals(time + 5, scheduled.queue.first().approveAt)
        assertEquals(alreadyScheduled, scheduled.queue[1])
        assertNull(scheduled.queue.last().approveAt)
        assertTrue(settings.acceptsApp(waiting.pkg))
        assertFalse(settings.matchesNamedContact(waiting))
        assertFalse(settings.copy(sendReplies = true).replyAllowed(waiting))
        assertNull(scheduled.withSettings(settings.copy(enabled = false), time).nextInboxDeadline(time))
    }

    @Test
    fun sparseOrUnknownClassificationKeepsMessagesAndOnlyApprovedReasonsReject() {
        val sales = message.copy(id = "sale")
        val carrierProblem = message.copy(id = "carrier")
        val decisions = decodeTriage("""{"items":[{"id":"notice","tier":"ASTRA"},{"id":"sale","reject":"sales"},{"id":"carrier","reject":"carrier"}]}""",
            listOf(message, sales, carrierProblem))
        assertEquals(Triage(true, Tier.ASTRA), decisions[message.id])
        assertEquals(Triage(false, Tier.LUNA), decisions[sales.id])
        assertEquals(Triage(true, Tier.LUNA), decisions[carrierProblem.id])
        assertEquals(Triage(), decodeTriage("无效格式", listOf(message))[message.id])
    }

    @Test
    fun notificationFieldsRedactionsAndExactSenderGateAreIndependent() {
        val settings = AutomationSettings(enabled = true, apps = setOf(message.pkg), contacts = "小林\n 小黄 ",
            includeSender = false, redact = "abc", sendReplies = true)
        assertTrue(settings.replyAllowed(message))
        assertFalse(settings.replyAllowed(message.copy(sender = "小林同学")))
        assertFalse(settings.replyAllowed(message.copy(group = true)))
        assertFalse(settings.replyAllowed(message.copy(pkg = "com.google.android.gm")))
        assertFalse(settings.copy(contacts = "").replyAllowed(message))
        val submitted = settings.textForModel(message.copy(edited = true, body = "改成了 abc"))
        assertEquals("来源应用：微信\n消息：改成了 [已隐藏]", submitted)
        assertEquals("来源应用：微信", settings.copy(includeBody = false).textForModel(message))
    }

    @Test
    fun usageSumsReportedCallsAtTheirOwnPricesAndOmitsMixedRateWindows() {
        val meter = UsageMeter()
        meter.record(UsageEvent("gpt-6-luna", TokenUsage(1_000_000, 100_000, 500_000, 100_000)))
        meter.record(UsageEvent("gpt-6.2-sol-2026-09-01", TokenUsage(10_000, 2_000), UsageWindow(400, "2s")))
        val actual = meter.summary()!!
        assertEquals("0.23", actual.usd)
        assertEquals(1_010_000L, actual.input)
        assertEquals(102_000L, actual.output)
        assertNull(actual.tokensRemaining)
        meter.record(UsageEvent("gpt-6.2-sol", null))
        assertNull(meter.summary()?.usd)
        assertNull(meter.summary()?.input)
    }

    @Test
    fun geminiReasoningTokensAndUnknownPricingAreDistinguished() {
        val usage = geminiUsage(obj("promptTokenCount" to 200, "candidatesTokenCount" to 14,
            "thoughtsTokenCount" to 20, "toolUsePromptTokenCount" to 50, "cachedContentTokenCount" to 125))
        assertEquals(TokenUsage(250, 34, 125), usage)
        assertNull(estimateUsd("unlisted", usage!!))
        val meter = UsageMeter()
        meter.record(UsageEvent("unlisted", usage, UsageWindow(120, "5s")))
        val label = meter.summary()!!.label()
        assertTrue(label.contains("不可估算"))
        assertTrue(label.contains("模型速率窗口剩余 120 Token"))
        assertFalse(label.contains("余额"))
    }

    @Test
    fun failureMessageUsesActualTaskAndFitsAVisibleSingleLine() {
        assertEquals("本次任务微信重要消息未能完成，请手动完成",
            AutomationReport(message.id, message.title, "错误", 1, failed = true).failure)
        assertEquals("本次任务查看小林的消息未能完成，请手动完成", incompleteLine("查看小林的消息\n后接描述"))
        assertNull(AutomationReport(message.id, message.title, "成功", 1).failure)
    }
}
