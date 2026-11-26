package ai.andmore.ui

import ai.andmore.AndmoreViewModel
import ai.andmore.MainActivity
import ai.andmore.UiState
import ai.andmore.control.ControlIssue
import ai.andmore.control.ControlTarget
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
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
    var menu by remember { mutableStateOf(false) }
    var allowSend by remember { mutableStateOf(false) }
    var allowVision by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    val target = targets.firstOrNull { it.pkg == pkg }

    LaunchedEffect(Unit) { targets = vm.availableControlTargets() }

    Text("手机控制", style = MaterialTheme.typography.headlineMedium)
    Text("选定一个 App 并填写任务。当前模型会读取该 App 的可见控件，按需点击、填写、滚动或返回。", style = MaterialTheme.typography.bodyMedium)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = activity::openConversationAccessibility, enabled = !state.active) {
            Text(if (ui.automationScreenAccess) "管理无障碍" else "授权无障碍")
        }
        if (!ui.notificationsAllowed) {
            OutlinedButton(onClick = activity::allowNotifications, enabled = !state.active) { Text("允许停止通知") }
        }
    }
    Box {
        OutlinedButton(onClick = { menu = true }, enabled = !state.active && targets.isNotEmpty()) {
            Text(target?.title ?: "选择目标 App")
            Icon(Icons.Outlined.ExpandMore, "展开应用列表", Modifier.padding(start = 6.dp))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, modifier = Modifier.heightIn(max = 380.dp)) {
            targets.forEach { app ->
                DropdownMenuItem(text = { Text(app.title) }, onClick = { pkg = app.pkg; menu = false })
            }
        }
    }
    if (target != null) Text(target.pkg, style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedTextField(goal, { goal = it.take(1000) }, label = { Text("本次任务") },
        placeholder = { Text("例如：打开设置的关于手机，告诉我 Android 版本") },
        enabled = !state.active, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5)
    ControlToggle("允许本次发送或提交", allowSend, !state.active) { allowSend = it }
    ControlToggle("允许本次分析目标窗口截图", allowVision, !state.active && Build.VERSION.SDK_INT >= 34) { allowVision = it }
    if (Build.VERSION.SDK_INT < 34) Text("窗口截图辅助需要 Android 14+。此设备可使用无障碍控件操作。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (!ui.modelReady) Text("请先在模型设置完成 ChatGPT 登录或 API 配置。", color = MaterialTheme.colorScheme.error)

    if (state.active) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Button(onClick = vm::stopPhoneControl) { Text("停止操作") }
    } else {
        Button(onClick = { showConfirm = true }, enabled = target != null && goal.isNotBlank()) { Text("开始手机控制") }
    }

    if (state.step.isNotBlank()) {
        Text(state.step, style = MaterialTheme.typography.titleMedium)
        state.issue?.let { IssueCard(it, activity) }
        if (state.answer.isNotBlank()) Text(state.answer)
        state.usage?.let { Text(it.label(), style = MaterialTheme.typography.labelMedium) }
    }

    val recent = issues.filter { it.id != state.issue?.id }
    if (recent.isNotEmpty()) {
        Text("本机诊断记录", style = MaterialTheme.typography.titleMedium)
        recent.take(5).forEach { IssueCard(it, activity) }
    }
    state.failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }

    if (showConfirm && target != null) {
        AlertDialog(onDismissRequest = { showConfirm = false },
            title = { Text("控制 ${target.title}") },
            text = { Text(buildString {
                append("本次任务在目标应用前台且手机解锁时运行。可见控件文字会发给当前模型。")
                if (allowSend) append("\n已允许本次发送或提交。")
                if (allowVision) append("\n已允许必要时将目标窗口截图发送给视觉模型。")
                append("\n可随时从通知停止。")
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
private fun IssueCard(issue: ControlIssue, activity: MainActivity) {
    OutlinedCard(Modifier.fillMaxWidth()) {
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

@Composable
private fun ControlToggle(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, change, enabled = enabled)
    }
}
