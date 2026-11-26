package ai.andmore.control

import ai.andmore.agent.*
import ai.andmore.automation.ConversationAccessibility
import ai.andmore.automation.AccessibilityStatus
import ai.andmore.automation.bounds
import ai.andmore.automation.captureWindow
import ai.andmore.automation.phoneInteractive
import ai.andmore.automation.readAccessibilityStatus
import ai.andmore.automation.visibleNodes
import ai.andmore.device.analyzePicture
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.resume

data class ControlTarget(val title: String, val component: ComponentName) {
    val pkg get() = component.packageName
}

internal fun controlTargets(context: Context): List<ControlTarget> {
    val pm = context.packageManager
    return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
        PackageManager.ResolveInfoFlags.of(0)).mapNotNull { entry ->
        val info = entry.activityInfo ?: return@mapNotNull null
        if (info.packageName == context.packageName || !info.exported || !info.enabled) return@mapNotNull null
        ControlTarget(entry.loadLabel(pm).toString(), ComponentName(info.packageName, info.name))
    }.distinctBy { it.pkg }.sortedBy { it.title.lowercase() }
}

internal class PhoneControl(
    private val context: Context,
    private val target: ControlTarget,
    private val allowSend: Boolean,
    private val allowVision: Boolean,
    private val models: Models,
    private val model: ModelConfig,
    private val issue: suspend (String, String) -> ControlIssue
) {
    private data class Window(val service: ConversationAccessibility, val root: AccessibilityNodeInfo,
                              val display: Int)
    private data class Ref(val node: AccessibilityNodeInfo, val label: String, val view: String?, val checked: Boolean?)
    private data class Snapshot(val window: Int, val epoch: Long, val time: Long, val nodes: List<Ref>)
    private var latest: Snapshot? = null
    var inspected: Boolean = false
        private set

    suspend fun waitForTarget() {
        repeat(72) {
            val service = service()
            if (service.rootInActiveWindow?.packageName?.toString() == target.pkg) return
            delay(250)
        }
        throw ControlFailure("launch", "未能进入选定的应用窗口")
    }

    private fun service(): ConversationAccessibility {
        if (!phoneInteractive(context)) throw ControlFailure("locked", "请保持手机解锁并亮屏")
        if (readAccessibilityStatus(context) == AccessibilityStatus.OFF)
            throw ControlFailure("accessibility_disabled", "系统设置中的 Andmore 无障碍已关闭")
        return ConversationAccessibility.attached ?: throw ControlFailure("accessibility_binding", "Android 尚未连接 Andmore 无障碍服务")
    }

    private fun window(expected: Int? = null): Window {
        val service = service()
        val root = service.rootInActiveWindow
            ?: throw ControlFailure("window_unavailable", "当前窗口没有可访问的内容")
        val top = service.windows.firstOrNull { it.id == root.windowId && it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        if (top == null || !ControlPolicy.usesTargetWindow(target.pkg, root.packageName?.toString(), expected, root.windowId))
            throw ControlFailure("target_changed", "当前前台窗口与本次授权应用不一致")
        if (root.visibleNodes().any { it.isVisibleToUser && it.isEditable && sensitive(it) })
            throw ControlFailure("protected_window", "当前页面含受保护的输入框，请手动处理")
        return Window(service, root, top.displayId)
    }

    private fun label(node: AccessibilityNodeInfo): String = listOfNotNull(node.text, node.contentDescription, node.hintText)
        .map { it.toString().replace(Regex("[\\r\\n]+"), " ").trim().take(120) }
        .filter(String::isNotBlank).distinct().joinToString(" ").take(160)

    private fun sensitive(node: AccessibilityNodeInfo) = ControlPolicy.protectedField(label(node), node.isPassword) ||
        Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive

    private fun inspect(): ToolResult {
        val window = window()
        val visible = window.root.visibleNodes()
        val refs = visible.asSequence().filter {
            it.isEnabled && !sensitive(it) && (label(it).isNotBlank() || it.isEditable || it.isScrollable)
        }.take(75).map { Ref(it, label(it), it.viewIdResourceName, checked(it)) }.toList()
        latest = Snapshot(window.root.windowId, window.service.windowEpoch, SystemClock.elapsedRealtime(), refs)
        inspected = true
        return result(obj("app" to target.title, "nodes" to arr(refs.mapIndexed { i, ref ->
            obj("id" to i + 1, "label" to ref.label, "editable" to ref.node.isEditable,
                "scrollable" to ref.node.isScrollable,
                "checked" to ref.checked, "selected" to ref.node.isSelected.takeIf { it },
                "state" to ref.node.stateDescription?.toString()?.trim()?.take(140),
                "clickable" to (clickableParent(ref.node) != null))
        })))
    }

    private fun current(): Pair<Window, Snapshot> {
        val snapshot = latest ?: throw ControlFailure("inspect_required", "先重新检查当前窗口再继续操作")
        val window = window(snapshot.window)
        if (window.service.windowEpoch != snapshot.epoch || SystemClock.elapsedRealtime() - snapshot.time > 35_000) {
            latest = null
            throw ControlFailure("page_changed", "页面已切换或节点已过期，请重新检查")
        }
        return window to snapshot
    }

    private fun reference(id: Int, snapshot: Snapshot): AccessibilityNodeInfo {
        val ref = snapshot.nodes.getOrNull(id - 1) ?: throw ControlFailure("unknown_node", "本次页面检查中没有该控件编号")
        val node = ref.node
        if (!node.refresh() || !node.isEnabled || !node.isVisibleToUser || node.windowId != snapshot.window ||
            node.packageName?.toString() != target.pkg || node.viewIdResourceName != ref.view || label(node) != ref.label || sensitive(node))
            throw ControlFailure("node_changed", "控件已变动或不可用，请重新检查页面")
        return node
    }

    private fun clickableParent(node: AccessibilityNodeInfo) = generateSequence(node) { it.parent }.take(4).firstOrNull {
        it.windowId == node.windowId && it.packageName?.toString() == target.pkg &&
            it.isEnabled && it.isVisibleToUser && it.isClickable && !sensitive(it)
    }

    private fun checked(node: AccessibilityNodeInfo): Boolean? {
        val checkbox = node.takeIf { it.isCheckable } ?: clickableParent(node)?.takeIf { it.isCheckable } ?: return null
        val state = checkbox.stateDescription?.toString().orEmpty()
        return checkbox.isChecked.takeUnless { mixedToggleState.containsMatchIn(state) }
    }

    private fun click(node: AccessibilityNodeInfo) {
        val clickable = clickableParent(node) ?: throw ControlFailure("click", "所选控件不支持点击")
        val labels = listOf(label(node), label(clickable)).distinct()
        if (labels.all(String::isBlank)) throw ControlFailure("click", "控件没有可核对的标签")
        labels.forEach { ControlPolicy.checkAction(it, allowSend) }
        if (!clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            throw ControlFailure("click", "目标应用拒绝该控件的点击操作")
    }

    private fun enter(node: AccessibilityNodeInfo, text: String) {
        if (!node.isEditable || sensitive(node)) throw ControlFailure("type", "所选控件不是可填写的普通输入框")
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
            throw ControlFailure("type", "目标应用拒绝填写该输入框")
    }

    private suspend fun scroll(window: Window, node: AccessibilityNodeInfo?, direction: String) {
        val forward = direction == "down"
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (node?.performAction(action) == true) return
        val bounds = (node ?: window.root).bounds()
        if (bounds.width() < 60 || bounds.height() < 120)
            throw ControlFailure("scroll", "可滚动区域太小或没有有效位置")
        val lower = bounds.top + bounds.height() * 0.72f
        val upper = bounds.top + bounds.height() * 0.28f
        val path = Path().apply {
            moveTo(bounds.exactCenterX(), if (forward) lower else upper)
            lineTo(bounds.exactCenterX(), if (forward) upper else lower)
        }
        val gesture = GestureDescription.Builder().setDisplayId(window.display)
            .addStroke(GestureDescription.StrokeDescription(path, 0, 360)).build()
        val completed = withTimeoutOrNull(2200) {
            suspendCancellableCoroutine { continuation ->
                val callback = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (continuation.isActive) continuation.resume(true)
                    }
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (continuation.isActive) continuation.resume(false)
                    }
                }
                if (!window.service.dispatchGesture(gesture, callback, null) && continuation.isActive)
                    continuation.resume(false)
            }
        }
        if (completed != true) throw ControlFailure("scroll", "Android 没有完成这次滚动")
    }

    private suspend fun vision(question: String): ToolResult {
        if (!allowVision) throw ControlFailure("vision_consent", "本次没有授权将应用截图交给视觉模型")
        if (Build.VERSION.SDK_INT < 34) throw ControlFailure("vision_android", "自动单窗口截图需要 Android 14 或更新版本")
        val picture = withContext(Dispatchers.Main.immediate) {
            val (window, snapshot) = current()
            val picture = withTimeoutOrNull(5_000) { captureWindow(window.service, snapshot.window) }
                ?: throw ControlFailure("screenshot", "Android 未提供目标窗口截图，画面可能受系统保护")
            current()
            picture
        }
        return result(obj("observation" to analyzePicture(models, model, picture, question).take(4500)))
    }

    private fun result(data: JsonObject) = ToolResult("Android 无障碍", data, live = false, sensitive = true)

    private fun mobileTool(name: String, title: String, description: String, rules: JsonObject = obj("type" to "object"),
                           timeout: Long = 8_000, work: suspend (JsonObject) -> ToolResult): Tool =
        Tool(name, title, description, rules, setOf(Capability.ACCESSIBILITY), "Android 无障碍", timeout, serial = true) { args ->
            try {
                work(args)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val problem = issue((e as? ControlFailure)?.stage ?: name, serviceMessage(e))
                result(obj("error_id" to problem.id)).copy(error = "${problem.reason}（Error ID ${problem.id}）")
            }
        }

    private fun schema(fields: JsonObject, vararg required: String) =
        obj("type" to "object", "properties" to fields, "required" to arr(required.map { kotlinx.serialization.json.JsonPrimitive(it) }))

    fun tools(): List<Tool> {
        val id = obj("type" to "integer", "description" to "最近一次检查返回的控件编号")
        return listOf(
            mobileTool("inspect_phone", "检查应用页面", "读取选定应用当前窗口内可见控件。这是每次操作的前置步骤。") {
                withContext(Dispatchers.Main.immediate) { inspect() }
            },
            mobileTool("click_phone_node", "点击应用控件", "点击最近一次检查给出的有标签控件，每次点击后重查页面。",
                schema(obj("id" to id), "id")) { args ->
                withContext(Dispatchers.Main.immediate) {
                    val (_, snapshot) = current()
                    val node = reference(args.int("id") ?: 0, snapshot)
                    latest = null
                    click(node)
                    delay(350)
                    result(obj("action" to "click", "next" to "重新检查页面核对结果"))
                }
            },
            mobileTool("set_phone_toggle", "设置应用开关", "把支持读取状态的开关或复选框设置为所需状态。若已是该状态则保留。随后复查。",
                schema(obj("id" to id, "checked" to obj("type" to "boolean")), "id", "checked")) { args ->
                withContext(Dispatchers.Main.immediate) {
                    val (_, snapshot) = current()
                    val node = reference(args.int("id") ?: 0, snapshot)
                    val wanted = args.bool("checked") ?: throw ControlFailure("toggle", "需要明确设置开或关")
                    val before = checked(node) ?: throw ControlFailure("toggle", "系统未提供此控件的开关状态")
                    latest = null
                    if (before != wanted) click(node)
                    delay(350)
                    result(obj("action" to "toggle", "changed" to (before != wanted), "next" to "检查最新页面，核实开关状态"))
                }
            },
            mobileTool("type_phone_text", "填写普通输入框", "向最近一次检查确认的普通输入框填写文字。",
                schema(obj("id" to id, "text" to obj("type" to "string")), "id", "text")) { args ->
                withContext(Dispatchers.Main.immediate) {
                    val (_, snapshot) = current()
                    val node = reference(args.int("id") ?: 0, snapshot)
                    latest = null
                    enter(node, args.str("text"))
                    delay(250)
                    result(obj("action" to "type", "next" to "重新检查页面核对结果"))
                }
            },
            mobileTool("scroll_phone", "滚动应用页面", "向上或向下滚动，优先调用控件的滚动接口，必要时执行系统手势。id 可省略。",
                schema(obj("id" to id, "direction" to obj("type" to "string", "enum" to arr(listOf("up", "down").map { kotlinx.serialization.json.JsonPrimitive(it) }))), "direction")) { args ->
                withContext(Dispatchers.Main.immediate) {
                    val (window, snapshot) = current()
                    val node = args.int("id")?.let { reference(it, snapshot) }
                    latest = null
                    scroll(window, node, args.str("direction"))
                    delay(250)
                    result(obj("action" to "scroll", "next" to "重新检查页面核对结果"))
                }
            },
            mobileTool("back_phone", "应用内返回", "在已确认的目标前台窗口执行一次返回。") {
                withContext(Dispatchers.Main.immediate) {
                    val (window, _) = current()
                    latest = null
                    if (!window.service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                        throw ControlFailure("back", "Android 未接受返回操作")
                    delay(350)
                    result(obj("action" to "back", "next" to "重新检查页面核对结果"))
                }
            },
            mobileTool("analyze_phone_window", "分析当前应用截图", "在 Android 14+ 且本次已授权时，把已核对窗口交给视觉模型。先检查页面。",
                schema(obj("question" to obj("type" to "string")), "question"), 85_000) { args ->
                vision(args.str("question"))
            },
            mobileTool("finish_phone_task", "提交已核对的手机结果", "重新检查已完成的页面后单独调用，写明实际观察到的结果。",
                schema(obj("evidence" to obj("type" to "string")), "evidence")) { args ->
                withContext(Dispatchers.Main.immediate) {
                    current()
                    val evidence = args.str("evidence").trim().take(500).ifBlank {
                        throw ControlFailure("verify", "请提交页面中核对过的结果")
                    }
                    result(obj("phone_evidence" to evidence))
                }
            },
            mobileTool("report_task_incomplete", "标记任务未完成", "所要求的手机操作或核验未完成时调用，写明具体原因。",
                schema(obj("reason" to obj("type" to "string")), "reason")) {
                result(obj("incomplete" to true, "reason" to it.str("reason").take(400)))
            }
        )
    }

    private companion object {
        val mixedToggleState = Regex("mixed|indeterminate|半选|混合|部分选中", RegexOption.IGNORE_CASE)
    }
}
