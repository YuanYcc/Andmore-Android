package ai.andmore.automation

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

enum class AccessibilityStatus { OFF, CONNECTING, READY }

internal fun containsAccessibilityComponent(enabled: String, full: String, short: String) =
    enabled.split(':').any { it == full || it == short }

internal fun accessibilityStatus(enabled: Boolean, connected: Boolean) = when {
    !enabled -> AccessibilityStatus.OFF
    connected -> AccessibilityStatus.READY
    else -> AccessibilityStatus.CONNECTING
}

internal fun resolveAccessibility(registered: Boolean?, listed: Boolean?, connected: Boolean): AccessibilityStatus =
    when {
        listed == true || registered == true -> accessibilityStatus(true, connected)
        registered == false && listed == false -> AccessibilityStatus.OFF
        else -> AccessibilityStatus.CONNECTING
    }

internal fun readAccessibilityStatus(context: Context): AccessibilityStatus {
    val manager = context.getSystemService(AccessibilityManager::class.java)
    val component = ComponentName(context, ConversationAccessibility::class.java)
    // 某些系统在进程重新启动时会暂时读不到 Secure 列表。同时核对系统服务列表，
    // 只有明确查不到本服务时才显示关闭，读取失败不等于用户撤销授权。
    val registered = runCatching {
        val stored = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        containsAccessibilityComponent(stored.orEmpty(), component.flattenToString(), component.flattenToShortString())
    }.getOrNull()
    val listed = runCatching {
        manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any {
            ComponentName.unflattenFromString(it.id) == component
        }
    }.getOrNull()
    return resolveAccessibility(registered, listed, ConversationAccessibility.attached != null)
}

internal fun watchAccessibilitySettings(context: Context): Flow<Unit> = callbackFlow {
    val manager = context.getSystemService(AccessibilityManager::class.java)
    val listener = AccessibilityManager.AccessibilityServicesStateChangeListener { trySend(Unit) }
    manager.addAccessibilityServicesStateChangeListener(context.mainExecutor, listener)
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { trySend(Unit) }
    }
    val resolver = context.contentResolver
    val observed = runCatching {
        resolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            false, observer)
    }.isSuccess
    trySend(Unit)
    awaitClose {
        manager.removeAccessibilityServicesStateChangeListener(listener)
        if (observed) resolver.unregisterContentObserver(observer)
    }
}


// 进程退出原因只用于排查，单凭退出记录无法确定谁关闭了系统开关。
internal fun accessibilityOffReason(context: Context): String {
    val message = "系统设置中的 Andmore 无障碍已关闭"
    val lastConnected = context.getSharedPreferences("accessibility_diagnostics", Context.MODE_PRIVATE)
        .getLong("last_connected", 0)
    if (lastConnected == 0L) return message
    val exit = runCatching {
        context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, 8)
            .firstOrNull { it.processName == context.applicationInfo.processName && it.timestamp >= lastConnected }
    }.getOrNull()
    val reason = when (exit?.reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "内存不足"
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "进程崩溃"
        ApplicationExitInfo.REASON_ANR -> "进程无响应"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "系统记录为用户请求停止"
        null -> "未找到连接后退出记录"
        else -> "原因代码 ${exit.reason}"
    }
    return "$message。上次连接后：$reason"
}
