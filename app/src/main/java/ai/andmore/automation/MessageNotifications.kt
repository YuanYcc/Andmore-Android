package ai.andmore.automation

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class MessageNotifications : NotificationListenerService() {
    private val tasks = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watchingUnlock = false
    private val unlocked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) recover()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        listener = this
        if (!watchingUnlock) {
            ContextCompat.registerReceiver(this, unlocked, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED)
            watchingUnlock = true
        }
        recover()
    }

    override fun onListenerDisconnected() {
        if (listener === this) listener = null
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg == packageName || AutomationRuntime.cachedSettings()?.acceptsApp(pkg) == false || !messageCandidate(sbn)) return
        tasks.launch {
            serviceAttemptLocal {
                val config = AutomationRuntime.cachedSettings() ?: AutomationRuntime.read(applicationContext).settings
                if (!config.acceptsApp(pkg)) return@serviceAttemptLocal
                val item = parse(sbn, null)?.takeIf { config.accepts(pkg, it.sender) } ?: return@serviceAttemptLocal
                val label = runCatching {
                    val pm = packageManager
                    val app = pm.getApplicationInfo(pkg, android.content.pm.PackageManager.ApplicationInfoFlags.of(0))
                    pm.getApplicationLabel(app).toString().trim().take(100).ifBlank { null }
                }.getOrNull() ?: platformNames[pkg]
                AutomationRuntime.post(applicationContext, item.copy(sourceTitle = label))
            }
        }
    }

    private fun recover() {
        tasks.launch { serviceAttemptLocal { AutomationRuntime.recover(applicationContext) } }
    }

    override fun onDestroy() {
        if (listener === this) listener = null
        if (watchingUnlock) unregisterReceiver(unlocked)
        tasks.cancel()
        super.onDestroy()
    }

    companion object {
        @Volatile private var listener: MessageNotifications? = null

        internal fun accessGranted(context: Context): Boolean = context.getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(ComponentName(context, MessageNotifications::class.java))

        private fun messageCandidate(sbn: StatusBarNotification) = !sbn.isOngoing &&
            sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0

        private fun parse(sbn: StatusBarNotification, sourceTitle: String?): IncomingMessage? {
            if (!messageCandidate(sbn)) return null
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
                sbn.postTime, group = style?.isGroupConversation == true, sourceTitle = sourceTitle)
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
