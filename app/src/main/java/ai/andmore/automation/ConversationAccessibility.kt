package ai.andmore.automation

import ai.andmore.agent.Picture
import ai.andmore.agent.ServiceError
import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

class ConversationAccessibility : AccessibilityService() {
    override fun onServiceConnected() { attached = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (attached === this) attached = null
        super.onDestroy()
    }

    companion object {
        @Volatile internal var attached: ConversationAccessibility? = null
            private set
    }
}

internal suspend fun openVerifiedConversation(context: Context, item: IncomingMessage): VerifiedConversation? =
    withContext(Dispatchers.Main.immediate) {
        if (item.group || item.sender.isBlank() || !phoneInteractive(context)) return@withContext null
        val service = ConversationAccessibility.attached ?: return@withContext null
        val conversation = VerifiedConversation(service, item)
        if (conversation.root() == null) {
            val intent = MessageNotifications.contentIntent(item) ?: return@withContext null
            val options = if (Build.VERSION.SDK_INT >= 34) ActivityOptions.makeBasic().apply {
                @Suppress("DEPRECATION")
                setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            }.toBundle() else null
            if (runCatching { intent.send(context, 0, null, null, null, null, options) }.isFailure)
                return@withContext null
            repeat(12) {
                delay(250)
                if (!phoneInteractive(context)) return@withContext null
                if (conversation.root() != null) return@withContext conversation
            }
        }
        conversation.takeIf { it.root() != null }
    }

private fun AccessibilityNodeInfo.visibleNodes(): List<AccessibilityNodeInfo> {
    val result = mutableListOf<AccessibilityNodeInfo>()
    val stack = ArrayDeque<AccessibilityNodeInfo>()
    stack.add(this)
    while (stack.isNotEmpty() && result.size < 450) {
        val node = stack.removeFirst()
        result += node
        repeat(node.childCount.coerceAtMost(100)) { i -> node.getChild(i)?.let(stack::addLast) }
    }
    return result.filter { it.isVisibleToUser }
}

internal class VerifiedConversation(
    private val service: ConversationAccessibility,
    private val item: IncomingMessage
) {
    internal fun root(): AccessibilityNodeInfo? {
        if (!phoneInteractive(service)) return null
        val root = service.rootInActiveWindow?.takeIf { it.packageName?.toString() == item.pkg } ?: return null
        val screen = root.bounds()
        if (screen.height() < 1) return null
        val limit = screen.top + screen.height() / 4
        val matched = root.visibleNodes().any {
            it.bounds().centerY() in screen.top..limit &&
                sequenceOf(it.text, it.contentDescription).any { t -> t?.toString()?.trim() == item.sender }
        }
        return root.takeIf { matched }
    }

    suspend fun visibleText(): String = withContext(Dispatchers.Main.immediate) {
        val root = root() ?: return@withContext ""
        val screen = root.bounds()
        val lower = screen.top + screen.height() / 4
        val upper = screen.bottom - screen.height() / 7
        root.visibleNodes().filter { !it.isEditable && it.bounds().centerY() in lower..upper }
            .sortedBy { it.bounds().centerY() }.mapNotNull { node ->
                node.text?.toString()?.trim()?.take(350)?.takeIf { it.length >= 2 }
            }.distinct().takeLast(6).joinToString("\n").take(1_200)
    }

    suspend fun capture(): Picture? = withContext(Dispatchers.Main.immediate) {
        val verified = root() ?: return@withContext null
        val crop = verified.bounds()
        val callbackPicture = suspendCancellableCoroutine<Picture?> { continuation ->
            val callback = object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val picture = result.hardwareBuffer.use { buffer ->
                        if (!continuation.isActive) null else runCatching {
                            val original = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: return@runCatching null
                            val software = try { original.copy(Bitmap.Config.ARGB_8888, false) } finally { original.recycle() }
                            if (software == null) return@runCatching null
                            try {
                                val image = if (Build.VERSION.SDK_INT >= 34) software else {
                                    if (crop.left < 0 || crop.top < 0 || crop.right > software.width ||
                                        crop.bottom > software.height || crop.width() <= 0 || crop.height() <= 0)
                                        return@runCatching null
                                    Bitmap.createBitmap(software, crop.left, crop.top, crop.width(), crop.height())
                                }
                                try {
                                    val ratio = (1_200.0 / maxOf(image.width, image.height)).coerceAtMost(1.0)
                                    val scaled = if (ratio == 1.0) image else
                                        Bitmap.createScaledBitmap(image, (image.width * ratio).toInt().coerceAtLeast(1),
                                            (image.height * ratio).toInt().coerceAtLeast(1), true)
                                    try {
                                        val bytes = ByteArrayOutputStream()
                                        if (!scaled.compress(Bitmap.CompressFormat.JPEG, 80, bytes)) return@runCatching null
                                        Picture(Base64.getEncoder().encodeToString(bytes.toByteArray()))
                                    } finally { if (scaled !== image) scaled.recycle() }
                                } finally { if (image !== software) image.recycle() }
                            } finally { software.recycle() }
                        }.getOrNull()
                    }
                    if (continuation.isActive) continuation.resume(picture)
                }
                override fun onFailure(errorCode: Int) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
            val executor = Dispatchers.IO.asExecutor()
            try {
                if (Build.VERSION.SDK_INT >= 34) service.takeScreenshotOfWindow(verified.windowId, executor, callback)
                else if (Build.VERSION.SDK_INT >= 33) service.takeScreenshot(Display.DEFAULT_DISPLAY, executor, callback)
            } catch (_: RuntimeException) {
                if (continuation.isActive) continuation.resume(null)
            }
        }
        callbackPicture.takeIf { root() != null }
    }

    suspend fun prepareReply(text: String): (suspend () -> Unit)? = withContext(Dispatchers.Main.immediate) {
        if (composeField() == null) return@withContext null
        val send: suspend () -> Unit = {
            withContext(Dispatchers.Main.immediate) {
                val field = composeField() ?: throw ServiceError("消息输入框或会话已变更")
                if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                        Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }))
                    throw ServiceError("目标应用无法输入回复")
                delay(250)
                val nodes = root()?.visibleNodes() ?: throw ServiceError("输入后无法核对目标会话")
                if (nodes.none { it.isEditable && it.text?.toString() == text })
                    throw ServiceError("输入内容发生变化")
                val button = nodes.singleOrNull {
                    it.isClickable && it.isEnabled &&
                        sequenceOf(it.text, it.contentDescription).any { label -> label?.toString()?.trim() in setOf("发送", "Send") }
                } ?: throw ServiceError("无法唯一定位发送按钮")
                if (!button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) throw ServiceError("发送按钮未接受操作")
            }
        }
        send
    }

    private fun composeField(): AccessibilityNodeInfo? = root()?.visibleNodes()?.singleOrNull {
        it.isEditable && it.isEnabled && (it.isShowingHintText || it.text.isNullOrBlank())
    }
}

private fun AccessibilityNodeInfo.bounds() = Rect().also(::getBoundsInScreen)
