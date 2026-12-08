package ai.andmore.control

import ai.andmore.agent.*
import ai.andmore.automation.ConversationAccessibility
import ai.andmore.automation.AccessibilityStatus
import ai.andmore.automation.bounds
import ai.andmore.automation.captureWindow
import ai.andmore.automation.phoneInteractive
import ai.andmore.automation.readAccessibilityStatus
import ai.andmore.automation.visibleNodes
import ai.andmore.automation.wakeForPhoneTask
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
    private val model: ModelConfig?,
    private val learned: PhoneExperience? = null,
    private val issue: suspend (String, String) -> ControlIssue
) {
    private data class Window(val service: ConversationAccessibility, val root: AccessibilityNodeInfo,
                              val display: Int)
    private data class Ref(val node: AccessibilityNodeInfo, val label: String, val view: String?, val checked: Boolean?)
    private data class Snapshot(val window: Int, val epoch: Long, val time: Long, val nodes: List<Ref>,
                                val page: String, val appearance: String, val firstId: Int)
    private var latest: Snapshot? = null
    private var nextId = 1
    private val observed = mutableListOf<LearnedPhoneStep>()
    private val skill = mutableListOf<SkillStep>()
    private var skillOverflow = false
    var loadTimedOut = false
        private set

    suspend fun waitForTarget() {
        readPage(timeout = 18_000, launching = true)
    }

    fun learnedSteps(): List<LearnedPhoneStep> = observed.distinctBy { it.page to it.node }.take(5)

    fun skillSteps(): List<SkillStep> = skill.toList() + if (skillOverflow)
        listOf(SkillStep("limit", "", "")) else emptyList()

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

    private fun samplePage(): Snapshot? {
        val window = window()
        val visible = window.root.visibleNodes()
        if (visible.any { node ->
            (node.className?.toString() == "android.widget.ProgressBar" && node.rangeInfo == null) || loadingLabel.matches(label(node))
        }) return null
        val refs = visible.asSequence().filter {
            it.isEnabled && !sensitive(it) && (label(it).isNotBlank() || it.isEditable || it.isScrollable)
        }.take(75).map { Ref(it, label(it), it.viewIdResourceName, checked(it)) }.toList()
        if (refs.none { it.label.isNotBlank() || it.node.isEditable }) return null
        val page = phoneFingerprint(refs.joinToString("\u001f") { nodeKey(it) })
        val appearance = phoneFingerprint(refs.joinToString("\u001f") {
            "${it.label}:${it.checked}:${it.node.isSelected}:${it.node.bounds()}"
        })
        return Snapshot(window.root.windowId, window.service.windowEpoch, SystemClock.elapsedRealtime(),
            refs, page, appearance, nextId)
    }

    private fun nodeKey(ref: Ref) = phoneFingerprint((ref.view ?: "") + ":" +
        if (ref.node.isEditable) "editable:" + ref.node.hintText?.toString().orEmpty() else ref.label)

    private suspend fun readPage(timeout: Long = 9_000, launching: Boolean = false,
                                 before: Snapshot? = null, quickWait: Long = 0, expected: String = "",
                                 expectedPage: String? = null): Snapshot {
        requireAwake()
        val started = SystemClock.elapsedRealtime()
        val ready = awaitPhonePage(timeout) {
            val sample = try { samplePage() } catch (e: ControlFailure) {
                if (e.stage == "window_unavailable" || launching && e.stage == "target_changed") null else throw e
            }
            sample?.takeIf { expectedPage == null || it.page == expectedPage }
                ?.takeIf { expected.isBlank() || it.nodes.any { row -> row.label.equals(expected, ignoreCase = true) } }
                ?.takeIf { before == null || it.window != before.window || it.appearance != before.appearance ||
                SystemClock.elapsedRealtime() - started >= quickWait }?.let { "${it.window}:${it.appearance}" to it }
        }
        if (ready == null) {
            loadTimedOut = true
            latest = null
            throw ControlFailure("load_timeout", if (expected.isBlank()) "目标页面在限时内未加载出可操作的控件"
                else "限时内未出现下一步需要的控件")
        }
        latest = ready
        nextId += ready.nodes.size
        return ready
    }

    private fun pageData(page: Snapshot): JsonObject {
        val hint = learned?.steps?.firstNotNullOfOrNull { step ->
            if (step.page != page.page) return@firstNotNullOfOrNull null
            val index = page.nodes.indices.singleOrNull { nodeKey(page.nodes[it]) == step.node }
                ?: return@firstNotNullOfOrNull null
            obj("id" to page.firstId + index, "action" to step.action)
        }
        return obj("app" to target.title, "next_hint_from_local_experience" to hint,
            "nodes" to arr(page.nodes.mapIndexed { i, ref ->
                obj("id" to page.firstId + i, "label" to ref.label, "editable" to ref.node.isEditable,
                    "scrollable" to ref.node.isScrollable, "checked" to ref.checked,
                    "selected" to ref.node.isSelected.takeIf { it },
                    "state" to ref.node.stateDescription?.toString()?.trim()?.take(140),
                    "clickable" to (clickableParent(ref.node) != null))
            }))
    }

    private suspend fun afterAction(before: Snapshot, action: String, id: Int? = null, expected: String = "",
                                    wanted: Boolean? = null, direction: String? = null): ToolResult {
        latest = null
        val ref = id?.let { before.nodes.getOrNull(it - before.firstId) }
        val key = ref?.let(::nodeKey)
        val past = learned?.steps?.firstOrNull { it.page == before.page && it.node == key && it.action == action }
        val start = SystemClock.elapsedRealtime()
        val page = readPage(before = before, quickWait = preferredSettleMs(past, learned?.loadTimedOut == true), expected = expected)
        if (key != null && observed.size < 20) {
            observed += LearnedPhoneStep(before.page, key, action,
                (SystemClock.elapsedRealtime() - start).coerceAtMost(9_000))
        }
        rememberSkill(before, page, action, ref, wanted, direction)
        return result(obj("action" to action, "page" to pageData(page)))
    }

    private fun rememberSkill(before: Snapshot, after: Snapshot, action: String, ref: Ref?, wanted: Boolean? = null,
                              direction: String? = null) {
        if (skill.size >= 20) { skillOverflow = true; return }
        val key = ref?.let(::nodeKey)
        val replayable = when (action) {
            "click" -> ref != null && before.page != after.page && knownSkillNavigation(target.pkg, ref.label)
            "toggle" -> wanted != null && after.nodes.singleOrNull { nodeKey(it) == key }?.checked == wanted
            "scroll" -> direction in setOf("up", "down") && before.page != after.page
            else -> false
        }
        skill += SkillStep(action, before.page, after.page, key, wanted, direction, replayable)
    }

    suspend fun replay(draft: PhoneSkill, onStep: (String) -> Unit): String {
        if (!draft.canReplay || !draft.enabled || draft.pkg != target.pkg)
            throw ControlFailure("skill_disabled", "该技能未启用或没有可回放的步骤")
        var page = readPage()
        draft.steps.forEachIndexed { i, step ->
            onStep("已验证页面 · ${i + 1}/${draft.steps.size}")
            val (window, snapshot) = current()
            if (page.page != step.before || page != snapshot)
                throw ControlFailure("skill_page_changed", "第 ${i + 1} 步页面与草稿不符，已停止回放")
            val id = step.node?.let { key -> page.nodes.indices.singleOrNull { nodeKey(page.nodes[it]) == key }
                ?.plus(page.firstId) ?: throw ControlFailure("skill_node_changed", "第 ${i + 1} 步控件缺失或不唯一") }
            val node = id?.let { reference(it, page) }
            val wanted = step.checked
            val direction = step.direction
            latest = null
            when (step.action) {
                "click" -> {
                    val verified = node?.takeIf { knownSkillNavigation(target.pkg, label(it)) }
                        ?: throw ControlFailure("skill_node_changed", "草稿导航项无法核对")
                    click(verified)
                }
                "toggle" -> {
                    val actual = node?.let(::checked)
                    if (node == null || wanted == null || actual == null)
                        throw ControlFailure("skill_node_changed", "草稿开关当前状态无法读取")
                    if (actual != wanted) click(node)
                }
                "scroll" -> scroll(window, node, direction.takeIf { it in setOf("up", "down") }
                    ?: throw ControlFailure("skill_node_changed", "草稿滚动方向无效"))
                else -> throw ControlFailure("skill_disabled", "草稿有需要重新交给 Agent 的步骤")
            }
            page = readPage(before = snapshot, quickWait = 650, expectedPage = step.after)
            if (wanted != null && page.nodes.singleOrNull { nodeKey(it) == step.node }?.checked != wanted)
                throw ControlFailure("skill_verify", "第 ${i + 1} 步开关最终状态与草稿不符")
        }
        return "已回放并核对 ${draft.steps.size} 个界面步骤"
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
        val ref = snapshot.nodes.getOrNull(id - snapshot.firstId) ?: throw ControlFailure("unknown_node", "本次页面检查中没有该控件编号")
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
        return result(obj("observation" to analyzePicture(models, checkNotNull(model), picture, question).take(4500)))
    }

    private fun result(data: JsonObject) = ToolResult("Android 无障碍", data, live = false, sensitive = true)

    private suspend fun requireAwake() {
        if (!wakeForPhoneTask(context)) throw ControlFailure("locked", "未能唤醒手机，请亮屏解锁后重试")
    }

    private fun mobileTool(name: String, title: String, description: String, rules: JsonObject = obj("type" to "object"),
                           timeout: Long = 13_000, work: suspend (JsonObject) -> ToolResult): Tool =
        Tool(name, title, description, rules, setOf(Capability.ACCESSIBILITY), "Android 无障碍", timeout, serial = true) { args ->
            try {
                if (loadTimedOut) throw ControlFailure("load_timeout", "目标页面在限时内未加载出可操作的控件")
                if (name != "report_task_incomplete") requireAwake()
                work(args)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val problem = issue((e as? ControlFailure)?.stage ?: name, serviceMessage(e))
                result(obj("error_id" to problem.id, "fatal_phone" to (problem.stage == "load_timeout" || problem.stage == "locked")))
                    .copy(error = "${problem.reason}（Error ID ${problem.id}）")
            }
        }

    private fun schema(fields: JsonObject, vararg required: String) =
        obj("type" to "object", "properties" to fields, "required" to arr(required.map { kotlinx.serialization.json.JsonPrimitive(it) }))

    fun tools(): List<Tool> {
        val id = obj("type" to "integer", "description" to "最近一次检查返回的控件编号")
        return listOf(
            mobileTool("inspect_phone", "检查应用页面", "读取选定应用当前窗口内可见控件。这是每次操作的前置步骤。") {
                withContext(Dispatchers.Main.immediate) { result(pageData(readPage())) }
            },
            mobileTool("click_phone_node", "点击应用控件", "点击最近一次检查给出的有标签控件，每次点击后重查页面。",
                schema(obj("id" to id, "wait_for" to obj("type" to "string", "description" to
                    "可选，点击后确实必须出现且已知的完整控件标签。推测或不确定时省略。")), "id")) { args ->
                withContext(Dispatchers.Main.immediate) {
                    val (_, snapshot) = current()
                    val node = reference(args.int("id") ?: 0, snapshot)
                    latest = null
                    click(node)
                    afterAction(snapshot, "click", args.int("id"), args.str("wait_for").trim().take(160))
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
                    val updated = if (before == wanted) {
                        val page = readPage()
                        rememberSkill(snapshot, page, "toggle", snapshot.nodes[checkNotNull(args.int("id")) - snapshot.firstId], wanted)
                        result(obj("action" to "toggle", "page" to pageData(page)))
                    } else afterAction(snapshot, "toggle", args.int("id"), wanted = wanted)
                    updated.copy(data = JsonObject(updated.data + ("changed" to kotlinx.serialization.json.JsonPrimitive(before != wanted))))
                }
            },
            mobileTool("type_phone_text", "填写普通输入框", "向最近一次检查确认的普通输入框填写文字。",
                schema(obj("id" to id, "text" to obj("type" to "string")), "id", "text")) { args ->
                withContext(Dispatchers.Main.immediate) {
                    val (_, snapshot) = current()
                    val node = reference(args.int("id") ?: 0, snapshot)
                    latest = null
                    enter(node, args.str("text"))
                    afterAction(snapshot, "type", args.int("id"))
                }
            },
            mobileTool("scroll_phone", "滚动应用页面", "向上或向下滚动，优先调用控件的滚动接口，必要时执行系统手势。id 可省略。",
                schema(obj("id" to id, "direction" to obj("type" to "string", "enum" to arr(listOf("up", "down").map { kotlinx.serialization.json.JsonPrimitive(it) }))), "direction")) { args ->
                withContext(Dispatchers.Main.immediate) {
                    val (window, snapshot) = current()
                    val node = args.int("id")?.let { reference(it, snapshot) }
                    latest = null
                    scroll(window, node, args.str("direction"))
                    afterAction(snapshot, "scroll", args.int("id"), direction = args.str("direction"))
                }
            },
            mobileTool("back_phone", "应用内返回", "在已确认的目标前台窗口执行一次返回。") {
                withContext(Dispatchers.Main.immediate) {
                    val (window, snapshot) = current()
                    latest = null
                    if (!window.service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                        throw ControlFailure("back", "Android 未接受返回操作")
                    afterAction(snapshot, "back")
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
        val loadingLabel = Regex("""(?:加载中|正在加载|请稍候|loading|please wait)[.…。\s]*""", RegexOption.IGNORE_CASE)
        val mixedToggleState = Regex("mixed|indeterminate|半选|混合|部分选中", RegexOption.IGNORE_CASE)
    }
}
