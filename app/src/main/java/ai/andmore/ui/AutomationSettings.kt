package ai.andmore.ui

import ai.andmore.AndmoreViewModel
import ai.andmore.MainActivity
import ai.andmore.UiState
import ai.andmore.agent.serviceAttempt
import ai.andmore.agent.serviceMessage
import ai.andmore.auth.CHATGPT_PROFILE
import ai.andmore.automation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun AutomationSettingsScreen(ui: UiState, vm: AndmoreViewModel, activity: MainActivity) {
    val state by vm.automation.collectAsStateWithLifecycle()
    val active by vm.automationTier.collectAsStateWithLifecycle()
    val listenerConnected by MessageNotifications.connections.collectAsStateWithLifecycle()
    val binding by MessageNotifications.bindingStatus.collectAsStateWithLifecycle()
    val notificationStatus by AutomationRuntime.notificationStatus.collectAsStateWithLifecycle()
    var settings by remember(state.settings) { mutableStateOf(state.settings) }
    var triageMinutes by remember(state.settings) { mutableStateOf(state.settings.triageIntervalMinutes.toString()) }
    val validTriageMinutes = triageMinutes.toIntOrNull()?.let { it in triageIntervalRange } == true
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<AppChoice>>(emptyList()) }
    var showApps by rememberSaveable { mutableStateOf(false) }
    var showScopes by rememberSaveable { mutableStateOf(false) }
    var editingPackage by rememberSaveable { mutableStateOf<String?>(null) }
    var showPrivacy by rememberSaveable { mutableStateOf(false) }
    var showModels by rememberSaveable { mutableStateOf(false) }
    var apiCheck by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var showMonitor by rememberSaveable { mutableStateOf(false) }
    var showConversation by rememberSaveable { mutableStateOf(false) }
    var probing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { apps = vm.availableControlTargets().map { AppChoice(it.pkg, it.title) } }

    val installed = apps.associateBy(AppChoice::pkg)
    fun label(pkg: String) = installed[pkg]?.title ?: platformNames[pkg] ?: pkg
    val chosenNames = settings.apps.take(3).joinToString("、", transform = ::label)
    val chosenDescription = when (settings.apps.size) {
        0 -> "从已安装的 App 选择，也可添加包名"
        in 1..3 -> chosenNames
        else -> "$chosenNames 等 ${settings.apps.size} 个"
    }
    val defaultCount = contactNames(settings.contacts).size
    val customized = settings.apps.count { it in settings.appContacts }

    ControlHeader("重要消息", "本机先按名单筛选，再由 Luna 判断消息是否重要。", Icons.Outlined.FilterAlt)

    ControlSection("后台监听") {
        Text(active?.let { "当前执行 · ${it.name}" } ?: if (state.settings.enabled) "规则已启用" else "规则已暂停",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        PanelToggle("启用重要消息任务", settings.enabled) { settings = settings.copy(enabled = it) }
        PanelLink(when {
            listenerConnected -> "通知监听已连接"
            ui.automationNotificationAccess && binding == NotificationBinding.TIMED_OUT -> "通知已授权，连接超时"
            ui.automationNotificationAccess && binding == NotificationBinding.WAITING_CALLBACK -> "Android 已绑定，等待连接回调"
            ui.automationNotificationAccess -> "通知已授权，正在重连"
            else -> "授权读取通知"
        }, "请在通知使用权中开启「Andmore 重要消息」。这个授权与无障碍分开。", onClick = activity::openNotificationAccess)
        if (ui.automationNotificationAccess && !listenerConnected && binding == NotificationBinding.TIMED_OUT) {
            Text("可以重置通知监听连接。若系统仍未连接，可重新开启通知使用权。",
                style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { MessageNotifications.recoverBinding(activity, resetNow = true) }) {
                Text(if (android.os.Build.VERSION.SDK_INT >= 34) "重置监听连接" else "重试连接")
            }
        }
        PanelLink(if (showMonitor) "收起监听进度" else "倒计时与监听诊断", notificationStatus) {
            showMonitor = !showMonitor
        }
        if (showMonitor) {
            AutomationCountdown(state, active, listenerConnected, ui.automationNotificationAccess, binding)
            if (!ui.notificationsAllowed) TextButton(onClick = activity::allowNotifications) { Text("允许 Andmore 通知") }
            OutlinedButton(enabled = !probing, onClick = {
                scope.launch {
                    probing = true
                    try { vm.testAutomationListener() }
                    finally { probing = false }
                }
            }) { Text(if (probing) "正在自检…" else "自检通知回调") }
        }
        PanelLink("自动任务对话", "查看倒计时、模型调用和执行结果") { showConversation = true }
    }
    if (showConversation) AutomationConversationSheet(vm) { showConversation = false }

    ControlSection("初筛名单") {
        PanelLink("选择通知来源", chosenDescription) { showApps = true }
        HorizontalDivider()
        OutlinedTextField(settings.contacts, { settings = settings.copy(contacts = it.take(3000)) },
            label = { Text("默认联系人，每行一个") }, modifier = Modifier.fillMaxWidth(), maxLines = 5)
        Text(if (defaultCount == 0) "默认接收所选 App 的所有发件人" else "默认匹配 $defaultCount 位联系人",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        PanelLink("为单个 App 设置联系人", if (customized == 0) "各 App 默认使用上面的名单"
            else "$customized 个 App 使用独立名单", settings.apps.isNotEmpty()) { showScopes = true }
    }

    ControlSection("提交与执行") {
        PanelToggle("先编辑或确认，再提交给 AI", settings.review) { settings = settings.copy(review = it) }
        OutlinedTextField(triageMinutes, { raw ->
            triageMinutes = raw.filter(Char::isDigit).take(4)
            triageMinutes.toIntOrNull()?.takeIf { it in triageIntervalRange }?.let {
                settings = settings.copy(triageIntervalMinutes = it)
            }
        }, label = { Text("自动初筛间隔（分钟）") },
            supportingText = { Text(if (validTriageMinutes) "关闭逐条确认后，下一批通知按此间隔合并初筛"
                else "请输入 1 到 1439 分钟") },
            isError = !validTriageMinutes, modifier = Modifier.fillMaxWidth(), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        OutlinedTextField(settings.instruction, { settings = settings.copy(instruction = it.take(1000)) },
            label = { Text("识别重要消息后执行的任务") }, modifier = Modifier.fillMaxWidth(), maxLines = 4)
        PanelLink(if (showPrivacy) "收起消息字段与动作" else "消息字段与动作",
            "脱敏、打开会话和自动回复") { showPrivacy = !showPrivacy }
        if (showPrivacy) {
            PanelToggle("向模型提供发件人", settings.includeSender) { settings = settings.copy(includeSender = it) }
            PanelToggle("向模型提供正文", settings.includeBody) { settings = settings.copy(includeBody = it) }
            OutlinedTextField(settings.redact, { settings = settings.copy(redact = it.take(1400)) },
                label = { Text("发送前隐藏的词，每行一个") }, modifier = Modifier.fillMaxWidth(), maxLines = 4)
            AccessibilityRow(ui.accessibility, activity::openConversationAccessibility)
            PanelToggle("解锁后打开已核对的目标会话", settings.openConversation) {
                settings = settings.copy(openConversation = it)
            }
            PanelToggle("必要时分析会话截图（Android 14+）", settings.screenshots) {
                settings = settings.copy(screenshots = it)
            }
            PanelToggle("允许向名单内的个人会话自动回复", settings.sendReplies) {
                settings = settings.copy(sendReplies = it)
            }
        }

        val model = ui.modelProfiles.firstOrNull { it.id == settings.profileId }
        PanelLink(if (showModels) "收起模型与延时" else "模型与延时", model?.name ?: settings.profileId) {
            showModels = !showModels
        }
        if (showModels) {
            var delay by remember(state.settings) { mutableStateOf(settings.delayMinutes.toString()) }
            OutlinedTextField(delay, { raw ->
                delay = raw.filter(Char::isDigit).take(4)
                settings = settings.copy(delayMinutes = (delay.toIntOrNull() ?: 0).coerceIn(0, 1440))
            }, label = { Text("任务延迟分钟，0 表示尽快") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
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
        }
    }
    Button(onClick = { vm.saveAutomation(settings) }, enabled = validTriageMinutes && settings != state.settings,
        modifier = Modifier.fillMaxWidth().heightIn(min = 49.dp)) { Text("保存初筛与自动任务") }

    val inbox = state.queue.filter { it.phase == MessagePhase.INBOX }
    val queued = state.queue.count { it.phase != MessagePhase.INBOX }
    if (inbox.isNotEmpty() || queued > 0) {
        ControlSection("待处理消息") {
            if (queued > 0) Text("$queued 项等待执行", style = MaterialTheme.typography.bodySmall)
            state.nextInboxDeadline(System.currentTimeMillis())?.let { due ->
                val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(due))
                Text("最早初筛时间 $time", style = MaterialTheme.typography.bodySmall)
            }
            inbox.take(8).forEach { EditableNotification(it, state.settings, vm) }
        }
    }
    if (state.reports.isNotEmpty()) {
        ControlSection("最近任务结果") {
            state.reports.take(8).forEach { report ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(report.title, style = MaterialTheme.typography.titleSmall)
                        Text(report.text)
                        report.usage?.let { Text(it.label(), style = MaterialTheme.typography.labelMedium) }
                        report.failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }

    if (showApps) {
        val catalog = apps + settings.apps.filterNot { it in installed }.map { AppChoice(it, label(it)) }
        AppSelectionSheet(catalog, settings.apps, true, activity.packageName, { showApps = false }) { selected ->
            settings = settings.copy(apps = selected, appContacts = settings.appContacts.filterKeys { it in selected })
            showApps = false
        }
    }
    if (showScopes) {
        AppSelectionSheet(settings.apps.map { AppChoice(it, label(it)) }, emptySet(), false, activity.packageName,
            { showScopes = false }) {
            editingPackage = it.firstOrNull()
            showScopes = false
        }
    }
    editingPackage?.let { pkg ->
        ContactRuleDialog(label(pkg), settings.appContacts[pkg], { editingPackage = null }) { rule ->
            val values = settings.appContacts.toMutableMap()
            if (rule == null) values.remove(pkg) else values[pkg] = rule
            settings = settings.copy(appContacts = values)
            editingPackage = null
        }
    }
}

private enum class ContactScope(val label: String) {
    DEFAULT("跟随默认名单"), ALL("此 App 的所有发件人"), NAMED("只匹配下面的联系人")
}

@Composable
private fun ContactRuleDialog(app: String, current: List<String>?, dismiss: () -> Unit,
                              apply: (List<String>?) -> Unit) {
    var choice by remember { mutableStateOf(when {
        current == null -> ContactScope.DEFAULT
        current.isEmpty() -> ContactScope.ALL
        else -> ContactScope.NAMED
    }) }
    var draft by remember { mutableStateOf(current.orEmpty().joinToString("\n")) }
    val names = contactNames(draft)
    AlertDialog(onDismissRequest = dismiss, title = { Text("$app 的联系人") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ContactScope.entries.forEach { option ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(choice == option, role = Role.RadioButton, onClick = { choice = option }),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        RadioButton(choice == option, onClick = null)
                        Text(option.label)
                    }
                }
                if (choice == ContactScope.NAMED) {
                    OutlinedTextField(draft, { draft = it.take(3000) }, label = { Text("通知中的名字，每行一个") },
                        modifier = Modifier.fillMaxWidth(), maxLines = 4)
                }
            }
        },
        confirmButton = {
            Button(enabled = choice != ContactScope.NAMED || names.isNotEmpty(), onClick = {
                apply(when (choice) {
                    ContactScope.DEFAULT -> null
                    ContactScope.ALL -> emptyList()
                    ContactScope.NAMED -> names
                })
            }) { Text("保存名单") }
        }, dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

@Composable
private fun EditableNotification(item: IncomingMessage, settings: AutomationSettings, vm: AndmoreViewModel) {
    var body by remember(item.id, item.body) { mutableStateOf(item.body) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium)
            if (item.sender.isNotBlank()) Text(item.sender)
            OutlinedTextField(body, { body = it.take(3500) }, label = { Text("编辑要送给 AI 的正文") },
                modifier = Modifier.fillMaxWidth(), maxLines = 5)
            Text(settings.textForModel(item.copy(body = body)), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { vm.approveAutomation(item.id, body) }) { Text("提交给 AI") }
                TextButton(onClick = { vm.discardAutomation(item.id) }) { Text("忽略") }
            }
        }
    }
}

@Composable
private fun AutomationCountdown(
    state: AutomationState, active: Tier?, connected: Boolean, granted: Boolean, binding: NotificationBinding
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val deadline = state.nextInboxDeadline(now)
    LaunchedEffect(deadline) {
        if (deadline != null) {
            while (true) {
                now = System.currentTimeMillis()
                if (now >= deadline) break
                delay(minOf(1_000, deadline - now))
            }
        }
    }
    val left = state.secondsUntilTriage(now)
    val text = when {
        !state.settings.enabled -> "重要消息已暂停"
        !granted -> "等待系统通知读取授权"
        active != null -> "${active.name} 正在处理"
        left == 0L -> "倒计时已到，等待执行"
        left != null -> "下一批初筛 ${left / 60} 分 ${(left % 60).toString().padStart(2, '0')} 秒"
        !connected && binding == NotificationBinding.TIMED_OUT -> "通知监听连接超时"
        !connected -> "等待 Android 连接监听"
        state.settings.review -> "等待通知或逐条确认"
        else -> "等待符合名单的新通知"
    }
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

private data class AutomationLine(
    val id: String, val time: Long, val title: String, val text: String,
    val details: String? = null, val result: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AutomationConversationSheet(vm: AndmoreViewModel, close: () -> Unit) {
    val state by vm.automation.collectAsStateWithLifecycle()
    val lines = remember(state.traces, state.reports) {
        (state.traces.map { AutomationLine("trace-${it.id}", it.timestamp, it.stage, it.text) } +
            state.reports.map {
                val details = listOfNotNull(it.usage?.label(), it.failure).joinToString("\n").ifBlank { null }
                AutomationLine("result-${it.id}", it.timestamp, it.title, it.text, details, result = true)
            }).sortedByDescending { it.time }
    }
    ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text("自动任务对话", style = MaterialTheme.typography.titleLarge)
            if (lines.isEmpty()) Text("收到通知或执行自检后，处理记录会出现在这里。",
                modifier = Modifier.padding(vertical = 16.dp))
            else {
                val formatter = remember { java.text.DateFormat.getDateTimeInstance(
                    java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM) }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * .65f).dp),
                    reverseLayout = true, contentPadding = PaddingValues(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    items(lines, key = { it.id }) { line ->
                        Surface(shape = MaterialTheme.shapes.medium,
                            color = if (line.result) MaterialTheme.colorScheme.secondaryContainer else
                                MaterialTheme.colorScheme.surfaceContainer) {
                            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${line.title} · ${formatter.format(java.util.Date(line.time))}",
                                    style = MaterialTheme.typography.labelMedium)
                                SelectionContainer { Text(line.text) }
                                line.details?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                }
            }
        }
    }
}
