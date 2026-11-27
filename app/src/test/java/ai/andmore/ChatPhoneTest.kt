package ai.andmore

import ai.andmore.agent.*
import ai.andmore.control.*
import ai.andmore.device.*
import ai.andmore.store.Conversation
import ai.andmore.store.Preferences
import ai.andmore.store.Turn
import ai.andmore.tools.ServiceConfig
import ai.andmore.tools.Toolset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ChatPhoneTest {
    private val config = ModelConfig("兼容", "https://example.invalid", "fixture-only", "test-model")
    private val goal = "在 Hiddify 把微信、哔哩哔哩和高德地图加到绕过 VPN 列表"

    @Test
    fun chatProvidesRealHiddifyControlToTheSelectedModel() = runTest {
        var called = false
        var result: ToolResult? = null
        val device = object : DeviceActions {
            override suspend fun location(): Position = error("不应访问定位")
            override suspend fun screenshot(): Picture = error("不应要求截图")
            override suspend fun open(url: String, destination: Destination?, launcher: Boolean): String = error("不应打开网页")
            override suspend fun openVpnSettings(): String = error("不应打开系统 VPN 设置")
            override suspend fun controlPhoneApp(app: String, task: String, model: ModelConfig, options: PhoneTaskOptions): ToolResult {
                assertEquals("Hiddify", app)
                assertEquals(goal, task)
                assertSame(config, model)
                assertEquals(PhoneTaskOptions(useLuna = true, expandMainlandApps = true), options)
                called = true
                return ToolResult("fixture", obj("verified_result" to "三项已核对"))
            }
        }
        val models = object : Models {
            override fun session(config: ModelConfig, system: String, messages: List<Message>, tools: List<Tool>): ModelSession {
                assertTrue(system.contains(phoneAppTool))
                assertTrue(system.contains("Hiddify"))
                assertTrue(tools.single { it.name == phoneAppTool }.serial)
                assertEquals(goal, messages.single().text)
                return object : ModelSession {
                    override suspend fun next(onText: (String) -> Unit): List<FunctionCall> =
                        if (!called) listOf(FunctionCall("control", phoneAppTool, obj("app" to "Hiddify", "task" to goal)))
                        else emptyList()
                    override fun returnResults(results: List<Pair<FunctionCall, ToolResult>>) { result = results.single().second }
                }
            }
        }
        val tools = Toolset(device, ServiceConfig(Preferences(), emptyMap()), config, models, Http(),
            phoneRequest = "用Luna打开 Hiddify，将例如微信、哔哩哔哩和高德地图等常用大陆 App 设为绕过 VPN").tools()
        Agent(tools, models).reply(config, listOf(Message("user", goal)), emptyList(), {}, { _, _, _ -> })
        assertTrue(called)
        assertEquals("三项已核对", result?.data?.str("verified_result"))
    }

    @Test
    fun mainlandCandidateExpansionUsesInstalledPackagesAndHonorsAClosedList() {
        assertFalse(phoneTaskOptions("在 Hiddify 只添加微信和 QQ，不扩展", false, true).expandMainlandApps)
        assertTrue(phoneTaskOptions("用6Luna，不是只添加这三个，也看看其他大陆 App", false, false).expandMainlandApps)
        assertTrue(phoneTaskOptions("用6Luna，不是只添加这三个", false, false).useLuna)
        val installed = setOf("com.ss.android.ugc.aweme", "com.tencent.mobileqq", "com.example.douyin")
        assertEquals(listOf("抖音（com.ss.android.ugc.aweme）", "QQ（com.tencent.mobileqq）"),
            installedMainlandCandidates(installed))
    }

    @Test
    fun confirmedResultStopsWithoutAnotherModelTurn() = runTest {
        var turns = 0
        val models = object : Models {
            override fun session(config: ModelConfig, system: String, messages: List<Message>, tools: List<Tool>) =
                object : ModelSession {
                    override suspend fun next(onText: (String) -> Unit): List<FunctionCall> {
                        assertTrue(system.contains("Proxy only"))
                        return when (++turns) {
                            1 -> listOf(FunctionCall("1", "inspect_phone", obj()))
                            2 -> listOf(FunctionCall("2", "finish_phone_task", obj("evidence" to "三项已核对")))
                            else -> error("已有核对证据时避免新的模型调用")
                        }
                    }
                    override fun returnResults(results: List<Pair<FunctionCall, ToolResult>>) = Unit
                }
        }
        val tools = listOf(
            Tool("inspect_phone", "检查", "", obj(), emptySet(), "fixture") { ToolResult("fixture") },
            Tool("finish_phone_task", "完成", "", obj("properties" to obj("evidence" to obj("type" to "string"))),
                emptySet(), "fixture") { ToolResult("fixture", obj("phone_evidence" to it.str("evidence"))) }
        )
        val result = runPhoneAgent(models, tools, config, goal) { _, _ -> }
        assertEquals("三项已核对", result.evidence)
        assertNull(result.failure)
        assertEquals(2, turns)
    }

    @Test
    fun textWithoutADeviceResultCannotClaimCompletion() = runTest {
        val models = object : Models {
            override fun session(config: ModelConfig, system: String, messages: List<Message>, tools: List<Tool>) =
                object : ModelSession {
                    override suspend fun next(onText: (String) -> Unit): List<FunctionCall> {
                        onText("已完成")
                        return emptyList()
                    }
                    override fun returnResults(results: List<Pair<FunctionCall, ToolResult>>) = Unit
                }
        }
        val result = runPhoneAgent(models, emptyList(), config, goal) { _, _ -> }
        assertNull(result.evidence)
        assertEquals("未取得目标应用中可核对的任务结果", result.failure)
    }

    @Test
    fun installedTargetIsResolvedWithoutGuessingDuplicateAppNames() {
        val targets = listOf("app.hiddify.com" to "Hiddify", "one.copy" to "同名", "two.copy" to "同名")
        assertEquals("app.hiddify.com", selectPhoneApp("Hiddify VPN", targets, { it.first }, { it.second }).first)
        assertEquals("two.copy", selectPhoneApp("two.copy", targets, { it.first }, { it.second }).first)
        val duplicate = assertThrows(ControlFailure::class.java) {
            selectPhoneApp("同名", targets, { it.first }, { it.second })
        }
        assertEquals("app_ambiguous", duplicate.stage)
    }

    @Test
    fun protectedTurnsKeepOrdinaryHistoryAndDoNotLeakOnLaterSaves() {
        val older = List(61) { Conversation(turns = listOf(Turn(role = "user", text = "旧对话 $it"))) }
        val conversation = Conversation(turns = listOf(
            Turn(role = "user", text = "帮我保存 TXT"),
            Turn(role = "assistant", text = "已保存 Download/测试.txt"),
            Turn(role = "user", text = "读取私密资料"),
            Turn(role = "assistant", text = "私密正文", failure = "私密失败详情", historyProtected = true)
        ))
        val state = UiState(conversation = conversation, history = older)
        val saved = state.historyWith(conversation)
        assertEquals(62, saved.size)
        assertEquals(conversation.id, saved.first().id)
        assertEquals("已保存 Download/测试.txt", saved.first().turns[1].text)
        assertEquals("敏感结果已省略", saved.first().turns.last().text)
        assertNull(saved.first().turns.last().failure)
        val next = conversation.copy(turns = conversation.turns + Turn(role = "user", text = "再做一件事"))
        assertFalse(state.copy(history = saved).historyWith(next).first().turns.any { it.text == "私密正文" })
        assertEquals(older, state.copy(privateMode = true).historyWith(conversation))
    }

    @Test
    fun generatedTitleCannotReplaceManualRenameOrBringBackDeletedConversation() {
        val saved = Conversation(turns = listOf(Turn(role = "user", text = "请帮我写一个 TXT")))
        val state = UiState(conversation = saved, history = listOf(saved))
        assertEquals("未命名对话", saved.title)

        val generated = state.withHistoryTitle(saved.id, "创建测试文本", onlyIfUnnamed = true)
        assertEquals("创建测试文本", generated.history.single().title)
        val renamed = generated.withHistoryTitle(saved.id, "手机文件测试", onlyIfUnnamed = false)
        assertEquals("手机文件测试", renamed.conversation.title)
        assertEquals("手机文件测试", renamed.history.single().title)
        assertSame(renamed, renamed.withHistoryTitle(saved.id, "迟到摘要", onlyIfUnnamed = true))
        val deleted = renamed.copy(history = emptyList())
        assertSame(deleted, deleted.withHistoryTitle(saved.id, "迟到摘要", onlyIfUnnamed = true))
    }

    @Test
    fun temporaryModeCanCloseWithoutPersistingItsPreviousMessages() {
        val public = Conversation(turns = listOf(Turn(role = "user", text = "已保存的普通对话")))
        val entered = UiState(conversation = public, history = listOf(public)).switchTemporary()
        assertTrue(entered.privateMode)
        assertTrue(entered.conversation.turns.isEmpty())
        assertEquals(listOf(public), entered.history)
        val privateState = entered.copy(conversation = entered.conversation.copy(
            turns = listOf(Turn(role = "user", text = "临时内容"))))
        val busy = privateState.copy(busy = true)
        assertSame(busy, busy.switchTemporary())
        val exited = privateState.switchTemporary()
        assertFalse(exited.privateMode)
        assertTrue(exited.conversation.turns.isEmpty())
        assertNotEquals(privateState.conversation.id, exited.conversation.id)
        assertEquals(listOf(public), exited.history)
    }
}
