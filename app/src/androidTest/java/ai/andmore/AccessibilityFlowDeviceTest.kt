package ai.andmore

import ai.andmore.agent.*
import ai.andmore.automation.AccessibilityStatus
import ai.andmore.automation.readAccessibilityStatus
import ai.andmore.control.ControlIssue
import ai.andmore.control.ControlTarget
import ai.andmore.control.PhoneControl
import ai.andmore.control.checkButton
import ai.andmore.control.checkedMessage
import ai.andmore.control.checkText
import android.app.AlertDialog
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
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
class AccessibilityFlowDeviceTest {
    @Test
    fun restoresOriginalAndmoreTaskAfterOpeningAnotherApp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("andmore_control") == "isolated_emulator")
        val instrument = InstrumentationRegistry.getInstrumentation()
        val bridge = instrument.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var origin: MainActivity
            var taskId = -1
            scenario.onActivity { activity ->
                origin = activity
                taskId = activity.taskId
                activity.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            runBlocking {
                withTimeout(30_000) {
                    while (bridge.rootInActiveWindow?.packageName?.toString() != "com.android.settings") delay(200)
                }
                withContext(Dispatchers.Main) { origin.returnFromPhoneControl(taskId) }
                withTimeout(20_000) {
                    while (bridge.rootInActiveWindow?.packageName?.toString() != origin.packageName) delay(200)
                }
            }
            scenario.onActivity { activity ->
                assertSame(origin, activity)
                assertEquals(taskId, activity.taskId)
            }
        }
    }

    @Test
    fun bindingSurvivesPageExitAndRealNativeControlsCanBeClickedAndFilled() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("andmore_control") == "isolated_emulator")
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val bridge = instrument.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(bridge.executeShellCommand(command))
            .bufferedReader().use { it.readText().trim() }

        val existing = shell("settings get secure enabled_accessibility_services")
        val enabled = shell("settings get secure accessibility_enabled")
        try {
            shell("input keyevent 224")
            shell("wm dismiss-keyguard")
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val service = "ai.andmore/ai.andmore.automation.ConversationAccessibility"
                shell("settings put secure enabled_accessibility_services $service")
                shell("settings put secure accessibility_enabled 1")
                runBlocking {
                    withTimeout(35_000) {
                        while (readAccessibilityStatus(context) != AccessibilityStatus.READY) delay(150)
                    }
                }

                // 销毁可见页面不应改变系统授权。恢复后仍由系统持有同一个服务。
                scenario.moveToState(Lifecycle.State.CREATED)
                assertEquals(AccessibilityStatus.READY, readAccessibilityStatus(context))
                scenario.moveToState(Lifecycle.State.RESUMED)

                lateinit var input: EditText
                lateinit var marker: TextView
                lateinit var owner: AndmoreViewModel
                lateinit var dialog: AlertDialog
                lateinit var checkboxes: List<CheckBox>
                scenario.onActivity { activity ->
                    val fixture = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                    marker = TextView(activity).apply { text = "待验证" }
                    input = EditText(activity).apply {
                        hint = "测试输入框"
                        isSingleLine = true
                    }
                    val button = Button(activity).apply {
                        text = checkButton
                        setOnClickListener { marker.text = checkedMessage }
                    }
                    fixture.addView(button)
                    fixture.addView(marker)
                    fixture.addView(input)
                    checkboxes = listOf("微信", "哔哩哔哩", "高德地图").map { name ->
                        CheckBox(activity).apply {
                            text = name
                            isChecked = name == "哔哩哔哩"
                            fixture.addView(this)
                        }
                    }
                    dialog = AlertDialog.Builder(activity).setTitle("Andmore 自检").setView(fixture).show()
                    input.clearFocus()
                    button.requestFocus()
                    owner = ViewModelProvider(activity)[AndmoreViewModel::class.java]
                }
                val issue = runBlocking { withContext(Dispatchers.Main) { owner.runLocalControlCheck() } }
                assertNull(issue?.reason, issue)
                scenario.onActivity {
                    assertEquals(checkedMessage, marker.text.toString())
                    assertEquals(checkText, input.text.toString())
                }
                val model = object : Models {
                    override fun session(config: ModelConfig, system: String, messages: List<Message>, tools: List<Tool>): ModelSession =
                        error("设备回归测试只使用本机无障碍")
                }
                val target = ControlTarget("测试窗口", ComponentName(context, MainActivity::class.java))
                val control = PhoneControl(context, target, false, false, model, ModelConfig("", "", "", "")) { stage, reason ->
                    ControlIssue.create(stage, reason)
                }
                val tools = control.tools().associateBy { it.name }
                runBlocking {
                    for (name in listOf("微信", "哔哩哔哩", "高德地图")) {
                        val inspect = tools.getValue("inspect_phone").run(obj())
                        assertNull(inspect.error, inspect.error)
                        val match = inspect.data["nodes"].items().map { it.fields() }.single { it.str("label") == name }
                        assertEquals(name == "哔哩哔哩", match.bool("checked"))
                        val change = tools.getValue("set_phone_toggle").run(obj("id" to match.int("id"), "checked" to true))
                        assertNull(change.error, change.error)
                        assertEquals(name != "哔哩哔哩", change.data.bool("changed"))
                    }
                    val inspected = tools.getValue("inspect_phone").run(obj())
                    val verified = inspected.data["nodes"].items().map { it.fields() }
                    assertEquals(3, verified.count { it.str("label") in listOf("微信", "哔哩哔哩", "高德地图") && it.bool("checked") == true })
                    val finish = tools.getValue("finish_phone_task").run(obj("evidence" to "三个测试选项均已勾选"))
                    assertEquals("三个测试选项均已勾选", finish.data.str("phone_evidence"))
                }
                scenario.onActivity {
                    assertTrue(checkboxes.all { it.isChecked })
                    dialog.dismiss()
                }
            }
        } finally {
            val oldServices = existing.takeUnless { it == "null" }.orEmpty()
            shell("settings put secure enabled_accessibility_services '$oldServices'")
            shell("settings put secure accessibility_enabled " + (if (enabled == "1") "1" else "0"))
        }
    }
}
