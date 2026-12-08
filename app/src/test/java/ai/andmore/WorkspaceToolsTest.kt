package ai.andmore

import ai.andmore.agent.ServiceError
import ai.andmore.agent.obj
import ai.andmore.control.PhoneSkill
import ai.andmore.control.SkillStep
import ai.andmore.device.AndroidWorkspaceControl
import ai.andmore.device.ControlCommand
import ai.andmore.device.ControlOperation
import ai.andmore.device.ControlResultCode
import ai.andmore.device.WorkspaceTarget
import ai.andmore.device.downloadDestination
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorkspaceToolsTest {
    @Test
    fun downloadsStayInsidePublicDownloads() {
        assertEquals("reports/样例.txt", downloadDestination("https://example.test/file", "Download/reports/样例.txt").second)
        assertEquals("文件.txt", downloadDestination("https://example.test/%E6%96%87%E4%BB%B6.txt", "").second)
        for (bad in listOf("../out", "/etc/passwd", "/sdcard/Documents/out", "Download/../out", "x//y", "a\\b")) {
            assertThrows(ServiceError::class.java) { downloadDestination("https://example.test/file", bad) }
        }
        for (bad in listOf("http://example.test/a", "https://name:password@example.test/a", "file:///tmp/x", "https://example.test/a#b")) {
            assertThrows(ServiceError::class.java) { downloadDestination(bad, "") }
        }
    }

    @Test
    fun onlyAcceptsContinuousReplayableSkillSteps() {
        val navigate = SkillStep("click", "start", "routing", "settings", replayable = true)
        val toggle = SkillStep("toggle", "routing", "routing", "switch", checked = true, replayable = true)
        val draft = PhoneSkill("id", "测试", "Demo", "example.test", 1, 0, listOf(navigate, toggle))
        assertTrue(draft.canReplay)
        assertFalse(draft.copy(steps = listOf(toggle, navigate)).canReplay)
        assertFalse(draft.copy(steps = listOf(navigate, toggle.copy(replayable = false))).canReplay)
    }

    @Test
    fun localRevealUsesNegotiatedCommands() = runBlocking {
        var target: WorkspaceTarget? = null
        val port = AndroidWorkspaceControl { target = it; true }
        val command = ControlCommand("test", ControlOperation.REVEAL_FILE, "Download/test.txt", "test", obj("kind" to "FILE"))
        assertEquals(setOf(ControlOperation.REVEAL_FILE), port.capabilities().operations)
        assertEquals(ControlResultCode.UNSUPPORTED, port.execute(command.copy(version = 2)).code)
        assertNull(target)
        assertEquals(ControlResultCode.DENIED, port.execute(command.copy(arguments = obj("kind" to "unknown"))).code)
        assertNull(target)
        assertEquals(ControlResultCode.OK, port.execute(command).code)
        assertEquals(WorkspaceTarget(WorkspaceTarget.Kind.FILE, "Download/test.txt"), target)
    }
}
