package ai.andmore.automation

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.NotificationChannel
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

internal enum class NotificationBinding {
    IDLE, REQUESTING, WAITING_CALLBACK, CONNECTED, TIMED_OUT
}

internal suspend fun reconnectNotificationListener(
    allowed: () -> Boolean, request: (reset: Boolean) -> Unit, resetNow: Boolean = false,
    awaitCallback: suspend (Long) -> Boolean
): Boolean {
    val windows = listOf(1_000L, 2_500L, 4_500L)
    for ((index, window) in windows.withIndex()) {
        if (!allowed()) return false
        request(index == if (resetNow) 0 else windows.lastIndex)
        if (awaitCallback(window)) return true
    }
    return false
}

class MessageNotifications : NotificationListenerService() {
    private val tasks = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watchingUnlock = false
    private var timer: Job? = null
    private val unlocked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) recover()
        }
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent).also { binder ->
        if (binder != null && intent.action == SERVICE_INTERFACE) {
            boundService = this
            if (listener !== this) binding.value = NotificationBinding.WAITING_CALLBACK
            RunDiagnostics.record(this, "通知监听 Android 已调用 onBind")
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clearConnection()
        recoverBinding(applicationContext)
        return super.onUnbind(intent)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        listener = this
        connected.value = true
        binding.value = NotificationBinding.CONNECTED
        RunDiagnostics.record(this, "通知监听 已连接")
        tasks.launch { AutomationRuntime.note(applicationContext, "系统已连接通知监听", "连接") }
        timer?.cancel()
        timer = tasks.launch {
            AutomationRuntime.state.map { state ->
                val next = state.nextInboxMessage(System.currentTimeMillis())
                next?.approveAt?.let { next.id to it }
            }.distinctUntilChanged().collectLatest { pending ->
                    if (pending != null) {
                        delay((pending.second - System.currentTimeMillis()).coerceAtLeast(0))
                        // 在监听服务保持连接时补充一次触发，WorkManager 仍负责持久化恢复。
                        tasks.launch { serviceAttemptLocal { AutomationRuntime.runInbox(applicationContext, "通知监听计时") } }
                    }
                }
        }
        if (!watchingUnlock) {
            ContextCompat.registerReceiver(this, unlocked, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED)
            watchingUnlock = true
        }
        recover()
    }

    override fun onListenerDisconnected() {
        clearConnection()
        recoverBinding(applicationContext)
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg == packageName) {
            probe.get()?.takeIf { sbn.tag == it.tag }?.delivered?.complete(Unit)
            return
        }
        val cached = AutomationRuntime.cachedSettings()
        if (cached != null && pkg !in cached.apps && pkg != "com.tencent.mm") return
        tasks.launch {
            serviceAttemptLocal {
                val context = applicationContext
                val config = AutomationRuntime.cachedSettings() ?: AutomationRuntime.read(context).settings
                if (pkg !in config.apps && pkg != "com.tencent.mm") return@serviceAttemptLocal
                val app = platformNames[pkg] ?: pkg
                AutomationRuntime.note(context, "Android 已交付 $app 通知", "接收")
                if (!config.acceptsApp(pkg)) {
                    AutomationRuntime.note(context, if (config.enabled) "$app 未加入来源名单" else "重要消息任务尚未启用", "筛选")
                    return@serviceAttemptLocal
                }
                val summary = isSummary(sbn)
                if (sbn.isOngoing || summary && (pkg != "com.tencent.mm" ||
                        runCatching { activeNotifications.orEmpty() }.getOrDefault(emptyArray())
                            .any { it.groupKey == sbn.groupKey && !isSummary(it) && !it.isOngoing })) {
                    AutomationRuntime.note(context, "$app 的通知是常驻或重复汇总通知", "筛选")
                    return@serviceAttemptLocal
                }
                val item = parse(sbn, null, allowSummary = summary)
                if (item == null || !config.accepts(pkg, item.sender)) {
                    AutomationRuntime.note(context, if (item == null) "收到通知，但没有可识别的消息字段"
                        else "收到通知，但发件人未匹配初筛名单", "筛选")
                    return@serviceAttemptLocal
                }
                val label = runCatching {
                    val pm = packageManager
                    val app = pm.getApplicationInfo(pkg, android.content.pm.PackageManager.ApplicationInfoFlags.of(0))
                    pm.getApplicationLabel(app).toString().trim().take(100).ifBlank { null }
                }.getOrNull() ?: platformNames[pkg]
                AutomationRuntime.post(context, item.copy(sourceTitle = label))
            }
        }
    }

    private fun recover() {
        tasks.launch { serviceAttemptLocal { AutomationRuntime.recover(applicationContext) } }
    }

    private fun clearConnection() {
        timer?.cancel()
        if (boundService === this) boundService = null
        if (listener === this) {
            listener = null
            connected.value = false
            binding.value = NotificationBinding.IDLE
            RunDiagnostics.record(this, "通知监听 已断开")
        }
    }

    override fun onDestroy() {
        clearConnection()
        if (watchingUnlock) unregisterReceiver(unlocked)
        tasks.cancel()
        super.onDestroy()
    }

    companion object {
        @Volatile private var listener: MessageNotifications? = null
        private val connected = MutableStateFlow(false)
        internal val connections = connected.asStateFlow()
        @Volatile private var boundService: MessageNotifications? = null
        private val binding = MutableStateFlow(NotificationBinding.IDLE)
        internal val bindingStatus = binding.asStateFlow()
        private val bindingScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var reconnectJob: Job? = null

        internal fun component(context: Context) = ComponentName(context, MessageNotifications::class.java)

        private data class Probe(val tag: String, val delivered: CompletableDeferred<Unit>)
        private val probe = AtomicReference<Probe?>()

        internal suspend fun runProbe(context: Context): String = withContext(Dispatchers.IO) {
            if (!accessGranted(context)) throw ai.andmore.agent.ServiceError("系统尚未允许 Andmore 读取通知")
            withContext(Dispatchers.Main.immediate) { recoverBinding(context) }
            if (withTimeoutOrNull(9_000) { bindingStatus.first {
                    it == NotificationBinding.CONNECTED || it == NotificationBinding.TIMED_OUT
                } } != NotificationBinding.CONNECTED)
                throw ai.andmore.agent.ServiceError("通知监听连接超时，请检查系统授权后重试")
            val manager = context.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled())
                throw ai.andmore.agent.ServiceError("请先允许 Andmore 发送通知，再进行本机自检")
            val sample = Probe("andmore.probe.${UUID.randomUUID()}", CompletableDeferred())
            if (!probe.compareAndSet(null, sample)) throw ai.andmore.agent.ServiceError("通知自检正在运行")
            try {
                val channel = "automation_probe"
                manager.createNotificationChannel(NotificationChannel(channel, "通知监听自检", NotificationManager.IMPORTANCE_DEFAULT))
                manager.notify(sample.tag, 1, NotificationCompat.Builder(context, channel)
                    .setSmallIcon(ai.andmore.R.drawable.ic_andmore).setContentTitle("Andmore 通知监听自检")
                    .setContentText("验证 Android 通知回调").setOnlyAlertOnce(true).build())
                withTimeoutOrNull(5_000) { sample.delivered.await() }
                    ?: throw ai.andmore.agent.ServiceError("服务已连接，但没有收到系统投递的测试通知")
                val visible = runCatching {
                    listener?.activeNotifications.orEmpty().count { it.packageName == "com.tencent.mm" }
                }.getOrNull()
                "本机通知回调通过" + (visible?.let { "，当前状态栏有 $it 条微信通知" } ?: "")
            } finally {
                probe.compareAndSet(sample, null)
                sample.delivered.cancel()
                manager.cancel(sample.tag, 1)
            }
        }

        internal fun recoverBinding(context: Context, resetNow: Boolean = false) {
            val app = context.applicationContext
            bindingScope.launch {
                if (!accessGranted(app)) {
                    reconnectJob?.cancel()
                    binding.value = NotificationBinding.IDLE
                    return@launch
                }
                if (listener != null || reconnectJob?.isActive == true) return@launch
                binding.value = if (boundService != null) NotificationBinding.WAITING_CALLBACK else NotificationBinding.REQUESTING
                reconnectJob = launch {
                    var attempt = 0
                    val success = reconnectNotificationListener(
                        allowed = { accessGranted(app) },
                        request = { reset ->
                            if (listener == null) {
                                attempt++
                                val target = component(app)
                                // 普通重连在系统认为组件仍启用时可能直接返回。先解除旧连接，
                                // 再立即重连，系统通知读取授权由 Android 原样保留。
                                val resetRequested = if (reset && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                                    runCatching { requestUnbind(target) }.isSuccess else null
                                val requested = accessGranted(app) &&
                                    runCatching { requestRebind(target) }.isSuccess
                                resetRequested?.let {
                                    RunDiagnostics.record(app, if (it) "通知监听 已请求解除旧绑定" else "通知监听 解除旧绑定请求失败")
                                }
                                RunDiagnostics.record(app, "通知监听 第 $attempt 次重连请求 ${if (requested) "已提交系统" else "失败"}")
                            }
                        },
                        resetNow = resetNow,
                        awaitCallback = { timeout -> withTimeoutOrNull(timeout) { connections.first { it } } == true })
                    if (!success && listener == null) {
                        binding.value = if (accessGranted(app)) NotificationBinding.TIMED_OUT else NotificationBinding.IDLE
                        RunDiagnostics.record(app, if (boundService == null) "通知监听 未收到系统 onBind"
                            else "通知监听 已 onBind，未收到 onListenerConnected")
                    }
                }
            }
        }

        internal fun accessGranted(context: Context): Boolean = context.getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(component(context))

        private fun isSummary(sbn: StatusBarNotification) =
            sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0

        private fun parse(sbn: StatusBarNotification, sourceTitle: String?, allowSummary: Boolean = false): IncomingMessage? {
            if (sbn.isOngoing || isSummary(sbn) && !allowSummary) return null
            val n = sbn.notification
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
            val latest = style?.messages?.lastOrNull()
            val sender = latest?.person?.name?.toString()
                ?: n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            if (latest != null && latest.person == null) return null
            val body = latest?.text?.toString() ?: n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
                ?: n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            if (sender.isBlank() && body.isBlank()) return null
            val hash = MessageDigest.getInstance("SHA-256").digest(listOf(sbn.key, sender, body,
                (latest?.timestamp ?: sbn.postTime).toString()).joinToString("\u0000").toByteArray(StandardCharsets.UTF_8))
            val id = hash.take(18).joinToString("") { "%02x".format(it) }
            return IncomingMessage(id, sbn.key, sbn.packageName, sender.trim().take(180), body.take(3500),
                sbn.postTime, group = isSummary(sbn) || style?.isGroupConversation == true, sourceTitle = sourceTitle)
        }

        private fun matching(item: IncomingMessage): StatusBarNotification? {
            val service = listener ?: return null
            val sbn = runCatching { service.getActiveNotifications(arrayOf(item.notificationKey)).firstOrNull() }.getOrNull()
                ?: return null
            val current = parse(sbn, item.sourceTitle) ?: return null
            return sbn.takeIf { current.id == item.id && current.sender == item.sender && current.pkg == item.pkg && !current.group }
        }

        internal suspend fun contentIntent(item: IncomingMessage): PendingIntent? = withContext(Dispatchers.Main.immediate) {
            matching(item)?.notification?.contentIntent?.takeIf { it.creatorPackage == item.pkg }
        }

        internal suspend fun prepareReply(item: IncomingMessage, text: String): (suspend () -> Unit)? =
            withContext(Dispatchers.Main.immediate) {
                val n = matching(item)?.notification ?: return@withContext null
                val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) ?: return@withContext null
                if (style.messages.lastOrNull()?.person?.name?.toString()?.trim() != item.sender) return@withContext null
                val action = n.actions.orEmpty().singleOrNull { a ->
                    a.actionIntent.creatorPackage == item.pkg &&
                        (a.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY ||
                            a.title.toString().trim() in setOf("回复", "Reply")) &&
                        a.remoteInputs.orEmpty().count { it.allowFreeFormInput } == 1
                } ?: return@withContext null
                val input = action.remoteInputs.first { it.allowFreeFormInput }
                val send: suspend () -> Unit = {
                    withContext(Dispatchers.Main.immediate) {
                        val service = listener ?: throw ai.andmore.agent.ServiceError("通知监听已断开")
                        if (!phoneInteractive(service) || matching(item) == null)
                            throw ai.andmore.agent.ServiceError("发送前未能核对解锁状态和目标通知")
                        val fillIn = Intent()
                        RemoteInput.addResultsToIntent(arrayOf(input), fillIn, Bundle().apply { putCharSequence(input.resultKey, text) })
                        RemoteInput.setResultsSource(fillIn, RemoteInput.SOURCE_FREE_FORM_INPUT)
                        action.actionIntent.send(service, 0, fillIn)
                    }
                }
                send
            }
    }
}

internal fun phoneInteractive(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java).isInteractive &&
        !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

private inline fun serviceAttemptLocal(block: () -> Unit) {
    try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) {
        // 系统通知回调不能导致服务进程退出。提交失败时没有触发模型或外发操作。
    }
}
