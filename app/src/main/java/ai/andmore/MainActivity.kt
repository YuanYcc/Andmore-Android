package ai.andmore

import ai.andmore.agent.*
import ai.andmore.automation.RunDiagnostics
import ai.andmore.automation.MessageNotifications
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
import androidx.core.content.FileProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity(), DeviceActions {
    private val vm by viewModels<AndmoreViewModel>()
    private val phone by lazy { PhoneLocation(this) }
    internal val workspace by lazy { AndroidWorkspace(applicationContext) }
    internal val linux get() = AppServices.of(this).linux
    private val workspaceControl by lazy { AndroidWorkspaceControl(::revealWorkspaceTarget) }
    private var pendingLocation: CompletableDeferred<Boolean>? = null
    private var pendingScreen: CompletableDeferred<Boolean>? = null
    private var pendingLink: CompletableDeferred<Boolean>? = null
    private var pendingDocument: CompletableDeferred<Uri?>? = null
    private var selectedText: Pair<String, Uri>? = null
    private var continuousRequested = false
    private var projectionStarting = false

    private val locationLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pendingLocation?.complete(phone.permitted())
        vm.refreshPermissions()
    }
    private val notificationLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.refreshPermissions()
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

    fun openNotificationAccess() {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    MessageNotifications.component(this).flattenToString()))
        } catch (_: ActivityNotFoundException) {
            openSystemSetting(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        } catch (_: SecurityException) {
            openSystemSetting(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        }
    }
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

    fun manageSharedFiles() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: ActivityNotFoundException) {
            openSystemSetting(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        }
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

    internal suspend fun <T> withSharedFiles(operation: SharedFiles.() -> T): T = withContext(Dispatchers.IO) {
        try {
            workspace.sharedFiles().operation()
        } catch (_: SecurityException) {
            throw ServiceError("系统拒绝访问该文件，请检查文件权限")
        } catch (_: java.io.IOException) {
            throw ServiceError("文件操作失败，请检查路径、存储空间或文件是否仍存在")
        }
    }

    override suspend fun createTextDocument(name: String, contents: String): String =
        withSharedFiles { createText(name, contents) }

    override suspend fun listSharedFiles(path: String, filter: String): SharedFileListing =
        withSharedFiles { list(path, filter) }

    override suspend fun readSharedText(path: String, offset: Int, maxBytes: Int): UserDocument =
        withSharedFiles { readText(path, offset, maxBytes) }

    override suspend fun editSharedText(path: String, before: String, after: String): Pair<String, String> {
        val plan = withSharedFiles { smallTextEdit().plan(path, before, after) }
        confirmExternal("确认修改本机文件", plan.preview, localEdit = true) { "confirmed" }
        return plan.path to withSharedFiles { smallTextEdit().apply(plan) }
    }

    override suspend fun moveSharedFile(source: String, destination: String): String =
        withSharedFiles { move(source, destination) }

    override suspend fun findSharedFiles(query: String, root: String): FileSearch {
        val caller = currentCoroutineContext()
        return withSharedFiles {
            val matcher = NameMatcher(query.trim())
            search(query, root, { matcher.score(it) >= 84 }, allowRootSearch = false) { caller.ensureActive() }
        }
    }

    override suspend fun locateSharedFile(path: String): FileHit = withSharedFiles { locate(path) }

    override suspend fun installedApp(name: String): InstalledApp = workspace.app(name)

    override suspend fun findDeviceApps(query: String, includeUsage: Boolean, scanArtifacts: Boolean): AppLookup =
        workspace.findApps(query, includeUsage, scanArtifacts)

    override suspend fun showLocalTarget(target: WorkspaceTarget): Boolean = workspaceControl.reveal(target)

    private suspend fun revealWorkspaceTarget(target: WorkspaceTarget): Boolean {
        val verified = when (target.kind) {
            WorkspaceTarget.Kind.FILE -> locateSharedFile(target.resource).path
            WorkspaceTarget.Kind.APP -> installedApp(target.resource).pkg
        }
        return withContext(Dispatchers.Main.immediate) {
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@withContext false
            vm.openWorkspace(target.copy(resource = verified))
            true
        }
    }

    override suspend fun queueDownload(url: String, path: String): BackgroundDownload = workspace.download(url, path)

    override suspend fun downloadStatus(id: Long): BackgroundDownload = workspace.downloads(id).singleOrNull()
        ?: throw ServiceError("找不到 Andmore 的这笔下载")

    override suspend fun runLinux(operation: String): String = linux.agent(operation)

    internal suspend fun openSharedFile(path: String) {
        val file = withSharedFiles { forOpening(path) }
        val type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
            ?: "application/octet-stream"
        openLocalUri(FileProvider.getUriForFile(this, "$packageName.files", file), type)
    }

    internal fun openDownload(id: Long) {
        val uri = workspace.downloadUri(id) ?: throw ServiceError("下载尚未完成或文件已经移除")
        openLocalUri(uri, contentResolver.getType(uri) ?: "application/octet-stream")
    }

    private fun openLocalUri(uri: Uri, type: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: ActivityNotFoundException) { throw ServiceError("没有可用于打开此文件的应用") }
    }

    internal fun showAppSettings(pkg: String) {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))
    }

    internal fun openAppUsageAccess() = openSystemSetting(Settings.ACTION_USAGE_ACCESS_SETTINGS)

    override suspend fun readUserDocument(offset: Int, reference: String?, maxBytes: Int): UserDocument {
        val (access, picked) = withContext(Dispatchers.Main.immediate) {
            if (reference != null) return@withContext selectedText?.takeIf { it.first == reference }
                ?: throw ServiceError("文件授权已失效，请重新选择")
            if (offset != 0) throw ServiceError("请先选择要读取的文件")
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                throw ServiceError("请先返回 Andmore AI 选择要交给模型的文本文件")
            if (pendingDocument?.isActive == true) throw ServiceError("正在等待文件选择")
            val waiter = CompletableDeferred<Uri?>()
            pendingDocument = waiter
            try {
                vm.notice("请在系统文件选择器选取允许发送给模型的 UTF-8 文本文件")
                documentLauncher.launch(arrayOf("text/*", "application/json"))
                val uri = withTimeoutOrNull(55_000) { waiter.await() } ?: throw ServiceError("未选择文件")
                (java.util.UUID.randomUUID().toString() to uri).also { selectedText = it }
            } catch (_: ActivityNotFoundException) {
                throw ServiceError("此设备没有可用的文件选择器")
            } finally {
                waiter.cancel()
                pendingDocument = null
            }
        }
        return withContext(Dispatchers.IO) {
            if (picked.scheme != "content") throw ServiceError("文件选择器未返回受授权的文件")
            val info = contentResolver.query(picked, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { row ->
                    if (!row.moveToFirst()) return@use null
                    val display = row.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }
                        ?.let { row.getString(it)?.take(180) }
                    val size = row.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !row.isNull(it) }
                        ?.let { row.getLong(it).takeIf { size -> size >= 0 } }
                    display to size
                }
            val name = info?.first ?: "用户选择的文件"
            contentResolver.openInputStream(picked)?.use { it.readTextPage(name, offset, info?.second, maxBytes, reference = access) }
                ?: throw ServiceError("无法打开所选文件")
        }
    }

    private suspend fun confirmExternal(title: String, details: String, localEdit: Boolean = false, action: () -> String): String =
        withContext(Dispatchers.Main.immediate) {
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                throw ServiceError("返回 Andmore AI 后可确认外部操作")
            if (pendingLink != null) throw ServiceError("请先确认当前弹窗")
            val waiter = CompletableDeferred<Boolean>()
            pendingLink = waiter
            vm.askLink(LinkConfirmation(title, details, localEdit) { waiter.complete(it) })
            try {
                if (withTimeoutOrNull(48_000) { waiter.await() } != true)
                    throw ServiceError(if (localEdit) "用户未确认修改，文件未写入" else "用户未确认外部操作")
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
