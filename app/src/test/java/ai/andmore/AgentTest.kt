package ai.andmore

import ai.andmore.agent.*
import ai.andmore.device.*
import ai.andmore.linux.linuxToolError
import ai.andmore.store.Preferences
import ai.andmore.tools.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalTime

class AgentTest {
    private val config = ModelConfig("OpenAI", "https://example.test/v1", "LOCAL_TEST_CREDENTIAL", "test")
    private val empty = obj("type" to "object", "properties" to obj())

    @Test
    fun localEditRoundUsesReadAndVerifiedReceiptAndIsNotAdvertisedInOtherContexts() = runTest {
        val work = java.nio.file.Files.createTempDirectory("andmore-agent-test").toFile()
        val file = java.io.File(work, "Documents/demo.py").apply { parentFile.mkdirs(); writeText("print(1)") }
        val target = "Documents/demo.py"
        val device = object : DeviceActions {
            override suspend fun location(): Position = error("unused")
            override suspend fun screenshot(): Picture = error("unused")
            override suspend fun open(url: String, destination: Destination?, launcher: Boolean): String = error("unused")
            override suspend fun readSharedText(path: String, offset: Int, maxBytes: Int): UserDocument =
                SharedFiles(work).readText(path, offset, maxBytes)
            override suspend fun editSharedText(path: String, before: String, after: String): Pair<String, String> {
                val editor = SmallTextEdit(work)
                val plan = editor.plan(path, before, after)
                assertEquals("print(1)", file.readText())
                return plan.path to editor.apply(plan)
            }
        }
        val results = mutableListOf<ToolResult>()
        val models = object : Models {
            override fun session(config: ModelConfig, system: String, messages: List<Message>, tools: List<Tool>): ModelSession {
                assertTrue(system.contains("verified_write"))
                return object : ModelSession {
                    override suspend fun next(onText: (String) -> Unit) = when (results.size) {
                        0 -> listOf(FunctionCall("1", "read_shared_text", obj("path" to target)))
                        1 -> {
                            assertEquals("print(1)", results.single().data.str("contents"))
                            listOf(FunctionCall("2", "edit_shared_text", obj("path" to target, "before" to "print(1)", "after" to "print(2)")))
                        }
                        else -> {
                            assertTrue(results.last().data.bool("verified_write") == true)
                            onText("已核对修改")
                            emptyList()
                        }
                    }
                    override fun returnResults(resultsThisRound: List<Pair<FunctionCall, ToolResult>>) {
                        results += resultsThisRound.map { it.second }
                    }
                }
            }
        }
        try {
            val services = ServiceConfig(Preferences(), emptyMap())
            assertFalse(Toolset(device, services, config, models, Http()).tools().any { it.name == "edit_shared_text" })
            val tools = Toolset(device, services, config, models, Http(), allowTextEdits = true).tools()
            Agent(tools, models).reply(config, listOf(Message("user", "修改 $target")), emptyList(), {}, { _, _, _ -> })
            assertEquals("print(2)", file.readText())
        } finally { work.deleteRecursively() }
    }

    @Test
    fun reasoningUsesDeclaredLevelsAndNativeGeminiValues() {
        val official = reasoningOptions("OpenAI", "gpt-6.1-sol")
        assertEquals(listOf(null, "low", "medium", "high", "xhigh", "max"), official.map { it.wire })
        val declared = declaredReasoning(jsonObject("""{"supported_reasoning_levels":[{"effort":"low"},{"effort":"ultra"}]}"""))
        assertEquals(listOf(null, "low", "ultra"), reasoningOptions("ChatGPT", "provider-alias", declared).map { it.wire })
        assertEquals(0, geminiThinking("gemini-2.5-flash", ReasoningEffort.NONE)?.int("thinkingBudget"))
        assertEquals("MINIMAL", geminiThinking("gemini-3.6-flash", ReasoningEffort.MINIMAL)?.str("thinkingLevel"))
        assertNull(geminiThinking("gemini-3.6-flash", ReasoningEffort.ULTRA))
    }

    @Test
    fun linuxToolErrorKeepsOriginalPackageFailureAboveSummary() {
        val output = "ERROR: git: unable to write /usr/bin/git\n" +
            "Installing other packages\n".repeat(56) + "1 error, 27.6 MiB in 38 packages"
        val error = linuxToolError(1, output)
        assertTrue(error.contains("ERROR: git: unable to write /usr/bin/git"))
        assertTrue(error.contains("1 error, 27.6 MiB in 38 packages"))
    }

    @Test
    fun fileReadsUseReportedContextAndShareRemainingSpace() = runTest {
        val caps = mutableListOf<Int>()
        val reports = mutableListOf<UsageEvent>()
        val tool = Tool("read_shared_text", "读文件", "读取 UTF-8", empty, emptySet(), "test", serial = true) {
            val cap = it.fileReadLimit(defaultTextReadBytes)
            caps += cap
            ToolResult("test")
        }
        val models = object : Models {
            override fun session(config: ModelConfig, system: String, messages: List<Message>, tools: List<Tool>) =
                object : ModelSession {
                    var turn = 0
                    override suspend fun next(onText: (String) -> Unit): List<FunctionCall> = when (turn++) {
                        0 -> {
                            config.onUsage(UsageEvent(config.model, TokenUsage(90_000, 100)))
                            listOf(FunctionCall("1", tool.name, obj()), FunctionCall("2", tool.name, obj()))
                        }
                        1 -> {
                            config.onUsage(UsageEvent(config.model, TokenUsage(100_000, 100)))
                            listOf(FunctionCall("3", tool.name, obj()))
                        }
                        else -> emptyList()
                    }
                    override fun returnResults(results: List<Pair<FunctionCall, ToolResult>>) {
                        if (turn == 2) assertEquals(fileReadBudgetExhausted, results.single().second.error)
                    }
                }
        }
        Agent(listOf(tool), models).reply(config.copy(model = "gpt-4o", onUsage = { reports += it }),
            emptyList(), emptyList(), {}, { _, _, _ -> })
        assertEquals(2, caps.size)
        assertEquals(9_455, caps[0])
        assertTrue(caps[1] in 9_455..18_910)
        assertEquals(2, reports.size)
    }

    @Test
    fun executesParallelFunctionsThenUsesResultsForNextStep() = runTest {
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val results = mutableListOf<List<Pair<FunctionCall, ToolResult>>>()
        val session = object : ModelSession {
            override suspend fun next(onText: (String) -> Unit): List<FunctionCall> = when (results.size) {
                0 -> listOf(FunctionCall("1", "lookup_a", obj()), FunctionCall("2", "lookup_b", obj()))
                1 -> {
                    assertEquals(listOf("1", "2"), results.single().map { it.first.id })
                    listOf(FunctionCall("3", "details", obj("id" to results.single().first().second.data.str("id"))))
                }
                else -> { onText("查询完成"); emptyList() }
            }
            override fun returnResults(resultsThisRound: List<Pair<FunctionCall, ToolResult>>) { results += resultsThisRound }
        }
        val declarations = object : Models {
            override fun session(config: ModelConfig, system: String, messages: List<Message>, tools: List<Tool>): ModelSession {
                assertEquals(setOf("lookup_a", "lookup_b", "details"), tools.map { it.name }.toSet())
                return session
            }
        }
        val tools = listOf(
            Tool("lookup_a", "A", "", empty, emptySet(), "测试", 500) {
                first.complete(Unit)
                second.await()
                ToolResult("测试", obj("id" to "521"))
            },
            Tool("lookup_b", "B", "", empty, emptySet(), "测试", 500) {
                second.complete(Unit)
                first.await()
                ToolResult("测试")
            },
            Tool("details", "详情", "", obj("properties" to obj("id" to obj("type" to "string"))), emptySet(), "测试") {
                assertEquals("521", it.str("id"))
                ToolResult("测试")
            }
        )
        val text = StringBuilder()
        Agent(tools, declarations).reply(config, listOf(Message("user", "多任务")), emptyList(),
            { text.append(it) }, { _, _, _ -> })
        assertEquals("查询完成", text.toString())
        assertTrue(results.flatten().all { it.second.error == null })
    }

    @Test
    fun permissionDenialAndMissingKeysReturnErrorsWithoutFabricatingCards() = runTest {
        val device = object : DeviceActions {
            override suspend fun location(): Position = throw ServiceError("定位权限未授权")
            override suspend fun screenshot(): Picture = throw ServiceError("未获得屏幕共享授权")
            override suspend fun open(url: String, destination: Destination?, launcher: Boolean): String =
                throw ServiceError("用户未确认外部跳转")
        }
        val requested = listOf("get_current_location", "capture_screen", "search_nearby_places", "get_steam_library",
            "web_search", "read_user_document", "create_text_document")
        val returned = mutableMapOf<String, ToolResult>()
        val model = object : Models {
            override fun session(config: ModelConfig, system: String, messages: List<Message>, tools: List<Tool>) =
                object : ModelSession {
                    override suspend fun next(onText: (String) -> Unit) = if (returned.isNotEmpty()) emptyList() else
                        requested.map { FunctionCall(it, it, when (it) {
                            "web_search" -> obj("query" to "test")
                            "create_text_document" -> obj("contents" to "测试正文")
                            else -> obj()
                        }) }
                    override fun returnResults(results: List<Pair<FunctionCall, ToolResult>>) {
                        results.forEach { (call, result) -> returned[call.name] = result }
                    }
                }
        }
        val tools = Toolset(device, ServiceConfig(Preferences(), emptyMap()), config, model, Http()).tools()
        assertEquals(36, tools.size)
        assertEquals(tools.size, tools.map { it.name }.distinct().size)
        assertTrue(tools.all { it.description.isNotBlank() && it.source.isNotBlank() && it.timeoutMs > 0 })
        Agent(tools, model).reply(config, listOf(Message("user", "请求权限")), emptyList(), {}, { _, _, _ -> })
        assertEquals(requested.toSet(), returned.keys)
        assertTrue(returned.values.all { !it.error.isNullOrBlank() && it.cards.isEmpty() })
        assertEquals("当前设备无法新建文本文件", returned.getValue("create_text_document").error)
        assertTrue(returned.getValue("capture_screen").error!!.contains("授权"))
        assertTrue(returned.getValue("get_current_location").error!!.contains("授权"))
        assertTrue(returned.getValue("search_nearby_places").error!!.contains("未配置"))
    }

    @Test
    fun rejectsUnexpectedToolArgsAndSurfacesTimeoutAndExceptions() = runTest {
        val received = mutableListOf<ToolResult>()
        val model = object : Models {
            override fun session(config: ModelConfig, system: String, messages: List<Message>, tools: List<Tool>) =
                object : ModelSession {
                    override suspend fun next(onText: (String) -> Unit) = if (received.isNotEmpty()) emptyList() else listOf(
                        FunctionCall("1", "bad_args", obj("unexpected" to "value")),
                        FunctionCall("2", "slow", obj()),
                        FunctionCall("3", "http", obj()),
                        FunctionCall("4", "absent", obj())
                    )
                    override fun returnResults(results: List<Pair<FunctionCall, ToolResult>>) {
                        received += results.map { it.second }
                    }
                }
        }
        val tools = listOf(
            Tool("bad_args", "A", "", empty, emptySet(), "测试") { error("不得执行无效参数") },
            Tool("slow", "B", "", empty, emptySet(), "测试", 30) { delay(40); ToolResult("测试") },
            Tool("http", "C", "", empty, emptySet(), "测试") { throw HttpStatus(429) }
        )
        Agent(tools, model).reply(config, emptyList(), emptyList(), {}, { _, _, _ -> })
        assertEquals(listOf("工具参数格式无效", "工具执行超时", "服务请求受限（HTTP 429），请检查额度或稍后重试", "未知工具"),
            received.map { it.error })
    }

    @Test
    fun filtersSpoilersAndAvoidsAssertingUnknownOpeningHours() {
        val media = MediaQuery("game", "all", "", "", "boss raid,攻略", true)
        assertFalse(allowed("Blind playthrough final boss", media))
        assertFalse(allowed("无伤 攻略", media))
        assertTrue(allowed("First run", media))
        assertEquals(true, currentAmapHours("10:00-20:00", LocalTime.of(12, 0)))
        assertEquals(false, currentAmapHours("10:00-20:00", LocalTime.of(20, 0)))
        assertEquals(true, currentAmapHours("22:00-02:00", LocalTime.of(23, 30)))
        assertNull(currentAmapHours("22:00-02:00", LocalTime.of(1, 0)))
        assertNull(currentAmapHours("营业时间未知", LocalTime.NOON))
    }
}
