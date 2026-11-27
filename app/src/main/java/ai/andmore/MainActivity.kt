package ai.andmore

import ai.andmore.agent.*
import ai.andmore.automation.RunDiagnostics
import ai.andmore.control.ControlFailure
import ai.andmore.control.ControlTarget
import ai.andmore.control.PhoneTaskOptions
import ai.andmore.device.*
import ai.andmore.ui.AndmoreApp
import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

class MainActivity : ComponentActivity(), DeviceActions {
    private val vm by viewModels<AndmoreViewModel>()
    private val phone by lazy { PhoneLocation(this) }
    private var pendingLocation: CompletableDeferred<Boolean>? = null
    private var pendingScreen: CompletableDeferred<Boolean>? = null
    private var pendingLink: CompletableDeferred<Boolean>? = null
    private var pendingCreateDocument: CompletableDeferred<Uri?>? = null
    private var pendingDocument: CompletableDeferred<Uri?>? = null
    private var continuousRequested = false
    private var projectionStarting = false

    private val locationLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pendingLocation?.complete(phone.permitted())
        vm.refreshPermissions()
    }
    private val notificationLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.refreshPermissions()
    }
    private val createDocumentLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
        pendingCreateDocument?.complete(it)
    }
    private val documentLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        pendingDocument?.complete(it)
    }
    private val screenLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        val data = response.data
        val waiter = pendingScreen
        val grant = waiter?.isActive == true && response.resultCode == Activity.RESULT_OK && data != null
        val started = if (grant) runCatching {
            ContextCompat.startForegroundService(this, Intent(this, ProjectionService::class.java)
                .putExtra(ProjectionService.CONSENT, data)
                .putExtra(ProjectionService.CONTINUOUS, continuousRequested))
        }.isSuccess else false
        projectionStarting = started
        waiter?.complete(started)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        RunDiagnostics.record(this, "界面 Create")
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AndmoreApp(vm, this) }
    }

    override fun onResume() {
        RunDiagnostics.record(this, "界面 Resume")
        super.onResume()
        vm.foreground(true)
        vm.refreshPermissions()
        vm.recoverAutomation()
    }

    override fun onPause() {
        RunDiagnostics.record(this, "界面 Pause")
        vm.foreground(false)
        super.onPause()
    }

    override fun onDestroy() {
        RunDiagnostics.record(this, "界面 Destroy")
        pendingLocation?.complete(false)
        pendingScreen?.complete(false)
        pendingLink?.complete(false)
        pendingDocument?.complete(null)
        pendingCreateDocument?.complete(null)
        super.onDestroy()
    }

    fun connectChatGpt(clientId: String? = null) {
        vm.signInChatGpt(clientId) { authorization ->
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(authorization)).addCategory(Intent.CATEGORY_BROWSABLE))
            } catch (_: ActivityNotFoundException) {
                throw ServiceError("需要系统浏览器才能继续 ChatGPT 登录")
            }
        }
    }

    fun openNotificationAccess() = openSystemSetting(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    fun openConversationAccessibility() = openSystemSetting(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    internal fun launchControlTarget(target: ControlTarget) {
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
            throw ControlFailure("launch", "请回到 Andmore AI 后启动手机控制")
        try {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(target.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            throw ControlFailure("launch", "所选应用已卸载或启动入口已变化")
        } catch (_: SecurityException) {
            throw ControlFailure("launch", "Android 拒绝启动所选应用")
        }
    }

    internal suspend fun returnFromPhoneControl(originTaskId: Int) {
        fun resumed() = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        // 刚启动时立刻停止，目标窗口的切换可能仍在主队列等待。
        if (resumed()) delay(200)
        if (resumed()) return
        val moved = runCatching {
            val task = getSystemService(ActivityManager::class.java).appTasks
                .firstOrNull { it.taskInfo.taskId == originTaskId }
            task?.moveToFront()
            task != null
        }.getOrDefault(false)
        if (moved) delay(400)
        if (resumed()) return
        val launcher = ai.andmore.automation.ConversationAccessibility.attached ?: this
        launcher.startActivity(Intent(this, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private fun openSystemSetting(action: String) {
        try { startActivity(Intent(action)) }
        catch (_: ActivityNotFoundException) { vm.notice("此设备没有对应的系统设置入口") }
    }

    fun openSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    fun allowLocation() {
        if (pendingLocation?.isActive != true)
            locationLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    fun allowNotifications() = notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)

    override suspend fun location(): Position {
        if (!phone.permitted()) withContext(Dispatchers.Main.immediate) {
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                throw ServiceError("请返回 Andmore AI 后授权定位")
            if (pendingLocation?.isActive == true) throw ServiceError("正在等待定位权限")
            val waiter = CompletableDeferred<Boolean>()
            pendingLocation = waiter
            try {
                locationLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                if (withTimeoutOrNull(55_000) { waiter.await() } != true)
                    throw ServiceError("定位权限未授权，可在权限管理或系统设置中重新授权")
            } finally {
                waiter.cancel()
                pendingLocation = null
            }
        }
        return withContext(Dispatchers.Main.immediate) { phone.current() }
    }

    private suspend fun beginProjection(continuous: Boolean) = withContext(Dispatchers.Main.immediate) {
        if (pendingScreen?.isActive == true || projectionStarting || ProjectionService.state.value.active)
            throw ServiceError("屏幕共享已启动或正在等待授权")
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
            throw ServiceError("请返回 Andmore AI 后授权屏幕共享")
        val waiter = CompletableDeferred<Boolean>()
        pendingScreen = waiter
        continuousRequested = continuous
        try {
            val service = getSystemService(MediaProjectionManager::class.java)
            screenLauncher.launch(service.createScreenCaptureIntent())
            if (withTimeoutOrNull(55_000) { waiter.await() } != true) throw ServiceError("未获得屏幕共享授权")
            val result = withTimeoutOrNull(8_000) { ProjectionService.state.first { it.active || it.error != null } }
            if (result?.active != true) throw ServiceError(result?.error ?: "无法启动屏幕共享")
        } finally {
            waiter.cancel()
            pendingScreen = null
            projectionStarting = false
        }
    }

    override suspend fun screenshot(): Picture {
        val previous = ProjectionService.frame.value?.sequence ?: -1
        val wasActive = ProjectionService.state.value.active
        try {
            if (!wasActive) {
                vm.notice("授权后请在 5 秒内切换到要分析的页面")
                beginProjection(false)
            }
            return withTimeoutOrNull(16_000) {
                ProjectionService.frame.first { it != null && it.sequence > previous }?.picture
            } ?: throw ServiceError(ProjectionService.state.value.error ?: "未取得新画面，请重新截图")
        } finally {
            if (!wasActive && ProjectionService.state.value.active && !ProjectionService.state.value.continuous)
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) { stopProjection() }
        }
    }

    suspend fun startContinuous() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            throw ServiceError("请先在权限管理中允许通知，以便随时停止连续共享")
        beginProjection(true)
    }

    fun stopProjection() {
        stopService(Intent(this, ProjectionService::class.java))
    }

    override suspend fun open(url: String, destination: Destination?, launcher: Boolean): String {
        if (!AppLinks.validHttps(url)) throw ServiceError("无法打开无效链接")
        return confirmExternal(destination?.title ?: "外部链接", url) {
            openFromUser(url, destination ?: AppLinks.preferred(url), launcher)
        }
    }

    override suspend fun shareToWeChat(text: String): String =
        confirmExternal("微信分享", text) {
            try {
                startActivity(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text).setPackage("com.tencent.mm"))
                "已将内容交给微信分享界面，请在微信选择接收人"
            } catch (_: ActivityNotFoundException) {
                throw ServiceError("微信未安装或当前版本不支持此分享方式")
            }
        }

    override suspend fun openVpnSettings(): String = confirmExternal("Android VPN 设置", "打开 VPN 连接管理") {
        try {
            startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
            "已打开系统 VPN 设置。连接状态由系统和 VPN 应用管理。"
        } catch (_: ActivityNotFoundException) {
            throw ServiceError("此设备没有系统 VPN 设置入口")
        }
    }

    override suspend fun controlPhoneApp(app: String, task: String, model: ModelConfig, options: PhoneTaskOptions): ToolResult =
        vm.runChatPhoneControl(this, app, task, model, options)

    override suspend fun createTextDocument(name: String, contents: String): String {
        val title = name.trim().ifBlank { "测试.txt" }.let { if (it.endsWith(".txt", ignoreCase = true)) it else "$it.txt" }
        if (title.length > 120 || title.any { it.isISOControl() || it in "/\\:*?\"<>|" })
            throw ServiceError("请使用普通 TXT 文件名，不能包含目录或特殊字符")
        if (contents.isBlank()) throw ServiceError("请提供要写入 TXT 的文字")
        val picked = withContext(Dispatchers.Main.immediate) {
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                throw ServiceError("请先返回 Andmore AI 保存文本文件")
            if (pendingCreateDocument?.isActive == true) throw ServiceError("正在等待选择保存位置")
            val waiter = CompletableDeferred<Uri?>()
            pendingCreateDocument = waiter
            try {
                createDocumentLauncher.launch(title)
                withTimeoutOrNull(55_000) { waiter.await() } ?: throw ServiceError("未保存 TXT，已取消或超时")
            } catch (_: ActivityNotFoundException) {
                throw ServiceError("此设备没有可用的文件保存界面")
            } finally {
                waiter.cancel()
                pendingCreateDocument = null
            }
        }
        return withContext(Dispatchers.IO) {
            if (picked.scheme != "content") throw ServiceError("系统没有返回授权写入的文件")
            // 系统只授权写入用户刚确认创建的文件。
            contentResolver.openOutputStream(picked, "w")?.use { it.write(contents.toByteArray(Charsets.UTF_8)) }
                ?: throw ServiceError("无法写入所选位置")
            runCatching {
                contentResolver.query(picked, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull() ?: title
        }
    }

    override suspend fun readUserDocument(): UserDocument {
        val picked = withContext(Dispatchers.Main.immediate) {
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                throw ServiceError("请先返回 Andmore AI 选择要交给模型的文本文件")
            if (pendingDocument?.isActive == true) throw ServiceError("正在等待文件选择")
            val waiter = CompletableDeferred<Uri?>()
            pendingDocument = waiter
            try {
                vm.notice("请在系统文件选择器选取允许发送给模型的 UTF-8 文本文件")
                documentLauncher.launch(arrayOf("text/*", "application/json"))
                withTimeoutOrNull(55_000) { waiter.await() } ?: throw ServiceError("未选择文件")
            } catch (_: ActivityNotFoundException) {
                throw ServiceError("此设备没有可用的文件选择器")
            } finally {
                waiter.cancel()
                pendingDocument = null
            }
        }
        return withContext(Dispatchers.IO) {
            if (picked.scheme != "content") throw ServiceError("文件选择器未返回受授权的文件")
            val name = contentResolver.query(picked, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0)?.take(180) else null } ?: "用户选择的文件"
            val limit = 64 * 1024
            val bytes = contentResolver.openInputStream(picked)?.use { it.readNBytes(limit + 1) }
                ?: throw ServiceError("无法打开所选文件")
            if (bytes.size > limit) throw ServiceError("只读取 64 KB 以内的文本文件")
            val text = try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
            } catch (_: java.nio.charset.CharacterCodingException) {
                throw ServiceError("请选择 UTF-8 编码的文本文件")
            }
            if ('\u0000' in text) throw ServiceError("所选文件不是可读取的文本")
            UserDocument(name, text)
        }
    }

    private suspend fun confirmExternal(title: String, details: String, action: () -> String): String =
        withContext(Dispatchers.Main.immediate) {
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                throw ServiceError("返回 Andmore AI 后可确认外部操作")
            val waiter = CompletableDeferred<Boolean>()
            pendingLink = waiter
            vm.askLink(LinkConfirmation(title, details) { waiter.complete(it) })
            try {
                if (withTimeoutOrNull(48_000) { waiter.await() } != true) throw ServiceError("用户未确认外部操作")
                action()
            } finally {
                pendingLink = null
                vm.askLink(null)
            }
        }

    private fun openFromUser(url: String, target: Destination?, launcher: Boolean) = AppLinks.open(this, url, target, launcher)
    fun openFromUser(url: String) {
        runCatching { openFromUser(url, AppLinks.preferred(url), false) }.onFailure { vm.notice(serviceMessage(it)) }
    }
}
