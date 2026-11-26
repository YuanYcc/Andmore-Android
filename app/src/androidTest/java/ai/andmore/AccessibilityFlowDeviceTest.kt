package ai.andmore

import ai.andmore.automation.AccessibilityStatus
import ai.andmore.automation.readAccessibilityStatus
import ai.andmore.control.checkButton
import ai.andmore.control.checkedMessage
import ai.andmore.control.checkText
import android.app.AlertDialog
import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import android.widget.Button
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
