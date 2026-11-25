package ai.andmore.ui

import ai.andmore.AndmoreViewModel
import ai.andmore.MainActivity
import ai.andmore.UiState
import ai.andmore.agent.serviceAttempt
import ai.andmore.agent.serviceMessage
import ai.andmore.auth.CHATGPT_PROFILE
import ai.andmore.automation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

@Composable
internal fun AutomationSettingsScreen(ui: UiState, vm: AndmoreViewModel, activity: MainActivity) {
    val state by vm.automation.collectAsStateWithLifecycle()
    val active by vm.automationTier.collectAsStateWithLifecycle()
    var settings by remember(state.settings) { mutableStateOf(state.settings) }
    val scope = rememberCoroutineScope()
    var apiCheck by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }

    Text("重要消息与自动任务", style = MaterialTheme.typography.headlineMedium)
    Text(if (active == null) "空闲 · Luna" else "执行中 · ${active!!.name}", style = MaterialTheme.typography.labelMedium)
    Text("启用后，手机先在本地筛选通知。符合设置的内容会发送给所选模型。空队列时无模型调用。自动发送还需要单独启用。")

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = activity::openNotificationAccess) {
            Text(if (ui.automationNotificationAccess) "管理通知读取" else "授权读取通知")
        }
        OutlinedButton(onClick = activity::openConversationAccessibility) {
            Text(if (ui.automationScreenAccess) "管理无障碍" else "授权无障碍")
        }
    }
    AutomationSwitch("启用后台重要消息", settings.enabled) { settings = settings.copy(enabled = it) }
    Text("只监听勾选的 App", style = MaterialTheme.typography.titleMedium)
    platformNames.forEach { (id, app) ->
        AutomationSwitch(app, id in settings.apps) { checked ->
            settings = settings.copy(apps = if (checked) settings.apps + id else settings.apps - id)
        }
    }

    Text("发送给 AI 的内容", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(settings.contacts, { settings = settings.copy(contacts = it.take(1600)) },
        label = { Text("重要联系人，每行一个，空白代表选中的 App") },
        modifier = Modifier.fillMaxWidth(), maxLines = 5)
    AutomationSwitch("提供发件人", settings.includeSender) { settings = settings.copy(includeSender = it) }
    AutomationSwitch("提供正文", settings.includeBody) { settings = settings.copy(includeBody = it) }
    OutlinedTextField(settings.redact, { settings = settings.copy(redact = it.take(1400)) },
        label = { Text("发送前隐藏的词语，每行一个") }, modifier = Modifier.fillMaxWidth(), maxLines = 4)
    AutomationSwitch("先编辑或确认，再交给 AI", settings.review) { settings = settings.copy(review = it) }

    Text("任务权限与模型", style = MaterialTheme.typography.titleMedium)
    AutomationSwitch("已解锁时打开核对过的目标会话", settings.openConversation) {
        settings = settings.copy(openConversation = it)
    }
    AutomationSwitch("必要时将当前会话截图交给模型", settings.screenshots) {
        settings = settings.copy(screenshots = it)
    }
    AutomationSwitch("允许向名单中的个人会话自动回复", settings.sendReplies) {
        settings = settings.copy(sendReplies = it)
    }
    Text("尽量走通知快捷回复。需要触控时会核对当前会话和发送按钮。")
    OutlinedTextField(settings.instruction, { settings = settings.copy(instruction = it.take(1000)) },
        label = { Text("识别重要消息后执行的任务说明") }, modifier = Modifier.fillMaxWidth(), maxLines = 4)
    var delay by remember(state.settings) { mutableStateOf(settings.delayMinutes.toString()) }
    OutlinedTextField(delay, { raw ->
        delay = raw.filter(Char::isDigit).take(4)
        settings = settings.copy(delayMinutes = (delay.toIntOrNull() ?: 0).coerceIn(0, 1440))
    }, label = { Text("任务延迟分钟，0 表示尽快") }, modifier = Modifier.fillMaxWidth(), singleLine = true)

    val selected = ui.modelProfiles.firstOrNull { it.id == settings.profileId }
    Text("当前自动任务连接：${selected?.name ?: settings.profileId}")
    TextButton(onClick = {
        settings = settings.copy(profileId = ui.profile.id,
            accountId = ui.chatGptAccount?.clientId.takeIf { ui.profile.id == CHATGPT_PROFILE })
        apiCheck = null
    }) { Text("使用目前聊天的模型连接") }

    OutlinedTextField(settings.luna, { settings = settings.copy(luna = it.take(140)) },
        label = { Text("Luna 模型 ID") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
    OutlinedTextField(settings.sol, { settings = settings.copy(sol = it.take(140)) },
        label = { Text("Sol 模型 ID") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
    OutlinedTextField(settings.astra, { settings = settings.copy(astra = it.take(140)) },
        label = { Text("Astra 模型 ID") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
    TextButton(enabled = !checking, onClick = {
        val current = settings
        checking = true
        scope.launch {
            try { apiCheck = serviceAttempt { vm.checkAutomationModels(current) }.fold({ it }, ::serviceMessage) }
            finally { checking = false }
        }
    }) { Text(if (checking) "读取模型目录…" else "核对三档模型目录") }
    apiCheck?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    Button(onClick = { vm.saveAutomation(settings) }) { Text("保存自动任务设置") }

    val inbox = state.queue.filter { it.phase == MessagePhase.INBOX }
    if (inbox.isNotEmpty()) {
        Text("待提交给 AI 的消息", style = MaterialTheme.typography.titleMedium)
        inbox.take(8).forEach { item -> EditableNotification(item, state.settings, vm) }
    }
    val queued = state.queue.count { it.phase != MessagePhase.INBOX }
    if (queued > 0) Text("等待执行：$queued 项")
    if (state.reports.isNotEmpty()) {
        Text("最近任务结果", style = MaterialTheme.typography.titleMedium)
        state.reports.take(8).forEach { report ->
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(report.title, style = MaterialTheme.typography.titleMedium)
                    Text(report.text)
                    report.usage?.let { Text(it.label(), style = MaterialTheme.typography.labelMedium) }
                    report.failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}

@Composable
private fun EditableNotification(item: IncomingMessage, settings: AutomationSettings, vm: AndmoreViewModel) {
    var body by remember(item.id, item.body) { mutableStateOf(item.body) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium)
            if (item.sender.isNotBlank()) Text(item.sender)
            OutlinedTextField(body, { body = it.take(3500) }, label = { Text("编辑要送给 AI 的正文") },
                modifier = Modifier.fillMaxWidth(), maxLines = 6)
            Text(settings.textForModel(item.copy(body = body)), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { vm.approveAutomation(item.id, body) }) { Text("提交给 AI") }
                TextButton(onClick = { vm.discardAutomation(item.id) }) { Text("忽略") }
            }
        }
    }
}

@Composable
private fun AutomationSwitch(text: String, value: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, modifier = Modifier.weight(1f))
        Switch(value, change)
    }
}
