package ai.andmore

import ai.andmore.agent.*
import ai.andmore.automation.ConversationAccessibility
import ai.andmore.control.ControlFailure
import ai.andmore.control.ControlIssue
import ai.andmore.control.ControlTarget
import ai.andmore.control.PhoneControl
import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhoneControlDeviceTest {
    @Test
    fun inspectsAndClicksActualAndroidSettingsWindow() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("andmore_control") == "isolated_emulator")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = ControlTarget("Android 设置", ComponentName("com.android.settings", "com.android.settings.Settings"))
        withTimeout(30_000) {
            while (ConversationAccessibility.attached == null) delay(200)
        }
        val noModel = object : Models {
            override fun session(config: ModelConfig, system: String, messages: List<Message>, tools: List<Tool>): ModelSession =
                error("该用例不访问外部模型")
        }
        val issues = mutableListOf<ControlIssue>()
        val engine = PhoneControl(context, app, false, false, noModel, ModelConfig("", "", "", "")) { stage, reason ->
            ControlIssue.create(stage, reason).also(issues::add)
        }
        val tools = engine.tools().associateBy { it.name }
        withContext(Dispatchers.Main) {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            withTimeout(40_000) {
                while (true) {
                    try {
                        engine.waitForTarget()
                        break
                    } catch (e: ControlFailure) {
                        if (e.stage != "launch") throw e
                    }
                }
            }
        }
        val snapshot = tools.getValue("inspect_phone").run(obj())
        assertNull(snapshot.error, snapshot.error)
        val entries = snapshot.data["nodes"].items().map { it.fields() }
        val row = entries.firstOrNull {
            it.bool("clickable") == true && (it.str("label").startsWith("Network & internet") || it.str("label").contains("网络和互联网"))
        }
        assertNotNull("应在实际系统设置窗口中找到网络入口", row)
        val action = tools.getValue("click_phone_node").run(obj("id" to row!!.int("id")))
        assertNull(action.error, action.error)
        val stale = tools.getValue("click_phone_node").run(obj("id" to row.int("id")))
        assertEquals("inspect_required", issues.last().stage)
        assertEquals(issues.last().id, stale.data.str("error_id"))
        withTimeout(20_000) {
            while (true) {
                val next = tools.getValue("inspect_phone").run(obj())
                if (next.error == null && next.data["nodes"].items().any {
                        val label = it.fields().str("label")
                        label == "Internet" || label.contains("互联网")
                    }) break
                delay(300)
            }
        }
    }
}
