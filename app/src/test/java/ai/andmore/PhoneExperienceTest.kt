package ai.andmore

import ai.andmore.control.*
import ai.andmore.agent.*
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PhoneExperienceTest {
    @Test fun waitsForTwoMatchingReadySamplesAndStopsQuickly() = runTest {
        var attempt = 0
        val page = awaitPhonePage(9_000) {
            when (++attempt) {
                1 -> null
                2 -> "transition" to 2
                else -> "ready" to 3
            }
        }
        assertEquals(3, page)
        assertEquals(4, attempt)
        assertTrue(currentTime < 600)
    }

    @Test fun blankScreenHasBoundedWait() = runTest {
        assertNull(awaitPhonePage<String>(900) { null })
        assertEquals(900L, currentTime)
    }

    @Test fun experienceIsDeduplicatedSmallAndExpires() {
        val now = 3_000_000_000L
        val step = LearnedPhoneStep("page", "node", "click", 8_500)
        val items = (0..20).map { PhoneExperience("task$it", now, List(12) { step }) }
        val kept = retainPhoneExperience(listOf(PhoneExperience("expired", 0), items.first()) + items, now)
        assertEquals(12, kept.size)
        assertEquals(12, kept.distinctBy { it.key }.size)
        assertTrue(kept.all { it.steps.size == 5 })
        assertEquals(950L, preferredSettleMs(step, false))
        assertEquals(800L, preferredSettleMs(null, true))
        assertEquals(800L, preferredSettleMs(step.copy(waitMs = 150), true))
    }

    @Test fun loadingFailureEndsPhoneAgentWithoutAnotherModelCall() = runTest {
        var calls = 0
        val model = object : Models {
            override fun session(config: ModelConfig, system: String, messages: List<Message>, tools: List<Tool>) =
                object : ModelSession {
                    override suspend fun next(onText: (String) -> Unit): List<FunctionCall> {
                        check(++calls == 1)
                        return listOf(FunctionCall("1", "inspect_phone", obj()))
                    }
                    override fun returnResults(results: List<Pair<FunctionCall, ToolResult>>) = Unit
                }
        }
        val inspect = Tool("inspect_phone", "检查页面", "", obj(), emptySet(), "Android") {
            ToolResult("Android", obj("fatal_phone" to true, "error_id" to "AM-LOAD-TIMEOUT-TEST"), error = "页面加载超时")
        }
        val result = runPhoneAgent(model, listOf(inspect), ModelConfig("兼容", "https://example.invalid", "fixture", "test"),
            "读取页面") { _, _ -> }
        assertNull(result.evidence)
        assertEquals("页面加载超时", result.failure)
        assertEquals("AM-LOAD-TIMEOUT-TEST", result.errorId)
        assertEquals(1, calls)
    }
}
