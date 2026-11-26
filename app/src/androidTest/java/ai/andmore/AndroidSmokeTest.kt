package ai.andmore

import ai.andmore.device.AppLinks
import ai.andmore.device.ProjectionService
import ai.andmore.store.LocalStore
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import kotlinx.coroutines.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
class AndroidSmokeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context = instrumentation.targetContext
    private fun text(value: String): UiObject2 =
        checkNotNull(device.wait(Until.findObject(By.text(value)), 20_000)) { "未找到界面文字 $value" }
    private fun description(value: String): UiObject2 =
        checkNotNull(device.wait(Until.findObject(By.desc(value)), 20_000)) { "未找到界面控件 $value" }

    @Test
    fun launchesAndNavigatesSettingsAndHistory() {
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue(Build.VERSION.SDK_INT >= 33)
            text("Andmore AI")
            text("Continue with ChatGPT")
            text("使用 API Key").click()
            text("模型连接")
            text("查询可用模型")
            text("手机控制").click()
            text("连接与诊断")
            text("目标 App")
            text("开始手机控制")
            text("模型").click()
            text("ChatGPT 订阅").click()
            text("Continue with ChatGPT")
            text("插件").click()
            text("服务插件")
            text("地图与附近")
            text("记忆").click()
            text("本地记忆")
            if (!device.hasObject(By.text("自动任务"))) {
                val tabY = text("记忆").visibleBounds.centerY()
                device.swipe(device.displayWidth * 4 / 5, tabY, device.displayWidth / 4, tabY, 16)
            }
            text("自动任务").click()
            text("重要消息")
            text("授权读取通知")
            text("初筛名单")
            description("返回对话").click()
            description("对话历史").click()
            text("还没有保存的对话")
        }
    }

    @Test
    fun notificationAutomationStartsDisabledAndAndroidServicesRequireBindingPermissions() {
        assertFalse(LocalStore(context).automation().settings.enabled)
        val pm = context.packageManager
        val notifications = android.content.ComponentName(context, ai.andmore.automation.MessageNotifications::class.java)
        val automation = android.content.ComponentName(context, ai.andmore.automation.ConversationAccessibility::class.java)
        val flags = PackageManager.ComponentInfoFlags.of(0)
        assertEquals("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE", pm.getServiceInfo(notifications, flags).permission)
        assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", pm.getServiceInfo(automation, flags).permission)
    }

    @Test
    fun keystoreEncryptsFixtureAndAppDoesNotAcceptUnsafeSchemes() {
        val store = LocalStore(context)
        val fixture = "LOCAL_INSTRUMENTATION_FIXTURE"
        try {
            store.setSecret("instrumentation", fixture)
            assertEquals(fixture, store.secret("instrumentation"))
            val vault = File(context.noBackupFilesDir, "machine-login.aes")
            assertTrue(vault.isFile)
            assertFalse(vault.readBytes().toString(Charsets.UTF_8).contains(fixture))
            assertEquals(fixture, LocalStore(context).secret("instrumentation"))
            assertTrue(AppLinks.validHttps("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
            assertEquals("youtube", AppLinks.preferred("https://www.youtube.com/watch?v=dQw4w9WgXcQ")?.name)
            assertNull(AppLinks.preferred("https://youtube.com.example.org/"))
            assertFalse(AppLinks.validHttps("intent://view/#Intent;end"))
            assertFalse(AppLinks.validHttps("https://name:pw@example.org/"))
        } finally {
            store.setSecret("instrumentation", "")
        }
    }

    @Test
    fun deniesLocationThroughRealAndroidPermissionDialog() = runBlocking {
        assertNotEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val pending = CompletableDeferred<Throwable?>()
            val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
            try {
                scenario.onActivity { activity ->
                    scope.launch { pending.complete(runCatching { activity.location() }.exceptionOrNull()) }
                }
                val button = checkNotNull(device.wait(Until.findObject(By.text(Pattern.compile("(?i)don.t allow|deny"))), 20_000)) {
                    "定位系统对话框未显示拒绝选项"
                }
                button.click()
                val error = withTimeout(15_000) { pending.await() }
                assertTrue(error?.message.orEmpty().contains("定位权限未授权"))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun deniesScreenProjectionThroughRealAndroidConsentDialog() = runBlocking {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val pending = CompletableDeferred<Throwable?>()
            val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
            try {
                scenario.onActivity { activity ->
                    scope.launch { pending.complete(runCatching { activity.screenshot() }.exceptionOrNull()) }
                }
                val denial = checkNotNull(device.wait(Until.findObject(By.text(Pattern.compile("(?i)cancel|don.t allow"))), 20_000)) {
                    "MediaProjection 系统对话框未显示取消选项"
                }
                denial.click()
                val error = withTimeout(15_000) { pending.await() }
                assertTrue(error?.message.orEmpty().contains("屏幕共享授权"))
                assertFalse(ProjectionService.state.value.active)
            } finally {
                scope.cancel()
            }
        }
    }
}
