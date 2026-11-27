package ai.andmore.ui

import ai.andmore.AndmoreViewModel
import ai.andmore.MainActivity
import ai.andmore.UiState
import ai.andmore.automation.AccessibilityStatus
import ai.andmore.automation.RunDiagnostics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ai.andmore.control.ControlIssue
import ai.andmore.control.ControlTarget
import ai.andmore.control.checkButton
import ai.andmore.control.checkedMessage
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun PhoneControlSettings(ui: UiState, vm: AndmoreViewModel, activity: MainActivity) {
    val state by vm.phoneControl.collectAsStateWithLifecycle()
    val issues by vm.controlIssues.collectAsStateWithLifecycle()
    var targets by remember { mutableStateOf<List<ControlTarget>>(emptyList()) }
    var pkg by rememberSaveable { mutableStateOf<String?>(null) }
    var goal by remember { mutableStateOf("") }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var allowSend by remember { mutableStateOf(false) }
    var allowVision by remember { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    var showCheck by remember { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var diagnostic by remember { mutableStateOf<String?>(null) }
    val target = targets.firstOrNull { it.pkg == pkg }

    LaunchedEffect(Unit) { targets = vm.availableControlTargets() }

    ControlHeader("手机控制", "选一个 App，告诉 AI 你想在里面完成什么。", Icons.Outlined.TouchApp)

    ControlSection("连接与诊断") {
        AccessibilityRow(ui.accessibility, activity::openConversationAccessibility)
        PanelLink("获取运行日志", "查看本机诊断记录，按需复制", true) {
            scope.launch {
                diagnostic = withContext(Dispatchers.IO) {
                    runCatching { RunDiagnostics.report(activity) }.getOrElse { "暂时无法读取本机日志" }
                }
            }
        }
        if (ui.accessibility == AccessibilityStatus.OFF) {
            PanelLink("应用信息", "如果开关反复关闭，可检查系统的应用权限设置", !state.active, activity::openSettings)
        }
        if (ui.accessibility != AccessibilityStatus.OFF) {
            PanelLink("本机自检", "检查读取、点击和输入，无需调用模型", !state.active) { showCheck = true }
        }
        if (!ui.notificationsAllowed) {
            PanelLink("允许通知", "在操作目标 App 时，仍可从通知栏停止", !state.active, activity::allowNotifications)
        }
    }

    diagnostic?.let { report ->
        AlertDialog(onDismissRequest = { diagnostic = null }, title = { Text("运行日志") },
            text = {
                SelectionContainer {
                    Text(report, modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    activity.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Andmore 运行日志", report))
                    diagnostic = null
                    vm.notice("已复制运行日志")
                }) { Text("复制日志") }
            },
            dismissButton = { TextButton(onClick = { diagnostic = null }) { Text("关闭") } })
    }

    ControlSection("发起任务") {
        PanelLink("目标 App", target?.title ?: "从已安装的 App 中选择", !state.active && targets.isNotEmpty()) {
            selecting = true
        }
        OutlinedTextField(goal, { goal = it.take(1000) }, label = { Text("本次任务") },
            placeholder = { Text("打开关于手机，告诉我 Android 版本") },
            enabled = !state.active, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5,
            shape = RoundedCornerShape(16.dp))
        PanelLink(if (advanced) "收起本次授权" else "本次附加授权", null, !state.active) { advanced = !advanced }
        if (advanced) {
            PanelToggle("允许发送或提交", allowSend, !state.active) { allowSend = it }
            PanelToggle("允许分析当前窗口截图", allowVision, !state.active && Build.VERSION.SDK_INT >= 34) { allowVision = it }
            if (Build.VERSION.SDK_INT < 34) Text("窗口截图辅助需要 Android 14 或更新版本。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!ui.modelReady) Text("请先在模型设置登录 ChatGPT 或配置 API。", color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall)

        if (state.active) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            FilledTonalButton(onClick = vm::stopPhoneControl, modifier = Modifier.fillMaxWidth()) { Text("停止操作") }
        } else {
            Button(onClick = { showConfirm = true }, enabled = target != null && goal.isNotBlank(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 49.dp)) { Text("开始手机控制") }
        }
    }

    if (state.step.isNotBlank()) {
        ControlSection("任务结果") {
            Text(state.step, style = MaterialTheme.typography.titleSmall)
            state.issue?.let { IssueCard(it, activity) }
            if (state.answer.isNotBlank()) Text(state.answer)
            state.usage?.let { Text(it.label(), style = MaterialTheme.typography.labelMedium) }
        }
    }

    val recent = issues.filter { it.id != state.issue?.id }
    if (recent.isNotEmpty()) {
        ControlSection("本机诊断记录") {
            PanelLink(if (showHistory) "收起记录" else "查看记录", "${recent.size} 条") { showHistory = !showHistory }
            if (showHistory) recent.forEach { IssueCard(it, activity) }
        }
    }
    state.failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }

    if (selecting) AppSelectionSheet(targets.map { AppChoice(it.pkg, it.title) }, setOfNotNull(pkg), false,
        activity.packageName, { selecting = false }) { chosen ->
        pkg = chosen.firstOrNull()
        selecting = false
    }

    if (showCheck) LocalControlCheck(vm, activity) { showCheck = false }

    if (showConfirm && target != null) {
        AlertDialog(onDismissRequest = { showConfirm = false },
            title = { Text("控制 ${target.title}") },
            text = { Text(buildString {
                append("保持手机解锁。目标 App 的可见控件文字会发给当前模型。")
                if (allowSend) append("\n本次允许发送或提交。")
                if (allowVision) append("\n本次允许将目标窗口截图发送给视觉模型。")
                append("\n可从通知栏停止。")
            }) },
            confirmButton = { Button(onClick = {
                showConfirm = false
                vm.startPhoneControl(activity, target, goal, allowSend, allowVision)
                allowSend = false
                allowVision = false
            }) { Text("确认并开始") } },
            dismissButton = { TextButton(onClick = { showConfirm = false }) { Text("取消") } })
    }
}

@Composable
private fun LocalControlCheck(vm: AndmoreViewModel, activity: MainActivity, close: () -> Unit) {
    var started by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var clicked by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var issue by remember { mutableStateOf<ControlIssue?>(null) }

    LaunchedEffect(started) {
        if (started) {
            issue = vm.runLocalControlCheck()
            finished = true
        }
    }

    AlertDialog(onDismissRequest = close,
        title = { Text("本机无障碍自检") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (finished && issue == null) "读取、点击和输入均通过" else "自检仅操作这个对话框。")
                OutlinedButton(onClick = { clicked = true }) { Text(checkButton) }
                if (clicked) Text(checkedMessage)
                OutlinedTextField(input, { input = it }, label = { Text("测试输入框") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                if (started && !finished) LinearProgressIndicator(Modifier.fillMaxWidth())
                issue?.let { IssueCard(it, activity) }
            }
        },
        confirmButton = {
            if (!started) Button(onClick = {
                clicked = false
                input = ""
                started = true
            }) { Text("开始自检") }
        },
        dismissButton = { TextButton(onClick = close) { Text("关闭") } })
}

@Composable
private fun IssueCard(issue: ControlIssue, activity: MainActivity) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(15.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Error ID ${issue.id}", style = MaterialTheme.typography.titleSmall)
            Text(issue.reason, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = {
                activity.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Error ID", issue.id))
            }) { Text("复制 Error ID") }
        }
    }
}
