package ai.andmore.automation

import android.accessibilityservice.AccessibilityServiceInfo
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

internal fun readAccessibilityStatus(context: Context): AccessibilityStatus {
    val manager = context.getSystemService(AccessibilityManager::class.java)
    val component = ComponentName(context, ConversationAccessibility::class.java)
    val registered = runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    }
    val enabled = registered.fold(
        onSuccess = { containsAccessibilityComponent(it.orEmpty(), component.flattenToString(), component.flattenToShortString()) },
        onFailure = {
            manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any {
                ComponentName.unflattenFromString(it.id) == component
            }
        }
    )
    return accessibilityStatus(enabled, ConversationAccessibility.attached != null)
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
