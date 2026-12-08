package ai.andmore.ui

import ai.andmore.AndmoreViewModel
import ai.andmore.MainActivity
import ai.andmore.agent.serviceAttempt
import ai.andmore.agent.serviceMessage
import ai.andmore.bridge.*
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun DeviceBridgeSettings(vm: AndmoreViewModel, activity: MainActivity) {
    var connection by remember { mutableStateOf<BridgeConnection?>(null) }
    var connectionEditor by rememberSaveable { mutableStateOf(false) }
    var connectionValue by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf(Build.MODEL.take(48).ifBlank { "我的 Android" }) }
    var prompt by rememberSaveable { mutableStateOf("") }
    var target by rememberSaveable { mutableStateOf("") }
    var devices by remember { mutableStateOf<List<BridgeDevice>>(emptyList()) }
    var tasks by remember { mutableStateOf<List<BridgeTask>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<BridgeTask?>(null) }
    var approvedScopes by remember { mutableStateOf<Set<BridgeScope>>(emptySet()) }
    var choose by remember { mutableStateOf(false) }
    val running by vm.relayTask.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    fun action(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { serviceAttempt { block() }.onFailure { error = serviceMessage(it) } }
            finally { busy = false }
        }
    }
    suspend fun refresh() {
        val connected = connection?.takeIf { it.signedIn } ?: return
        val client = DeviceBridge(connected)
        tasks = client.tasks()
        devices = client.devices().filterNot { it.id == connected.account.device.id }
    }
    LaunchedEffect(Unit) {
        serviceAttempt { vm.bridgeConnection() }.onSuccess {
            connection = it
            if (email.isBlank()) email = it.account.email
            if (it.account.device.name.isNotBlank()) name = it.account.device.name
        }.onFailure { error = serviceMessage(it) }
    }
    LaunchedEffect(connection, running) {
        while (connection?.signedIn == true) {
            if (!busy) serviceAttempt { refresh() }.onFailure { error = serviceMessage(it) }
            delay(10_000)
        }
    }
    Text("设备连接", style = MaterialTheme.typography.headlineMedium)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (busy || running != null) LinearProgressIndicator(Modifier.fillMaxWidth())
    val connected = connection ?: return
    if (!connected.signedIn) {
        var registrationOpen by remember(connected.base) { mutableStateOf(false) }
        LaunchedEffect(connected.base) {
            if (connected.base.isNotBlank()) serviceAttempt { DeviceBridge(connected).registrationOpen() }
                .onSuccess { registrationOpen = it }
        }
        SectionBox {
            if (connected.base.isBlank()) {
                Text("设备连接服务尚未配置。")
            } else {
            Text(if (registrationOpen) "使用邮箱验证码登录或注册。" else "已有账号可用邮箱登录。")
            OutlinedTextField(email, { email = it.take(180) }, label = { Text("邮箱") }, modifier = Modifier.fillMaxWidth(),
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("验证码") },
                    modifier = Modifier.weight(1f), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                TextButton(onClick = { action { DeviceBridge(connected).sendCode(email); vm.notice("验证码已发送") } },
                    enabled = !busy && email.isNotBlank()) { Text("发送验证码") }
            }
            OutlinedTextField(name, { name = it.take(48) }, label = { Text("设备名称") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Button(onClick = { action {
                val client = DeviceBridge(connected)
                val known = connected.account.device.id.takeIf { connected.base == client.address && connected.account.email.equals(email.trim(), true) }.orEmpty()
                val logged = BridgeConnection(client.address, client.verify(email, code, name, known))
                vm.saveBridgeConnection(logged)
                connection = logged
                code = ""
            } }, enabled = !busy && code.length == 6 && name.isNotBlank()) {
                Text(if (registrationOpen) "登录或注册" else "登录")
            }
            }
            if (!registrationOpen) Text("注册暂未开放。", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { connectionValue = connected.base; connectionEditor = true }) { Text("管理员连接设置") }
        }
        if (connectionEditor) {
            AlertDialog(onDismissRequest = { connectionEditor = false }, title = { Text("管理员连接设置") },
                text = {
                    OutlinedTextField(connectionValue, { connectionValue = it.take(2000) },
                        label = { Text("服务器 HTTPS 地址") }, modifier = Modifier.fillMaxWidth())
                },
                confirmButton = {
                    TextButton(enabled = !busy && connectionValue.isNotBlank(), onClick = { action {
                        val next = DeviceBridge(BridgeConnection(connectionValue.trim())).address
                        val saved = if (next == connected.base) connected else BridgeConnection(next)
                        vm.saveBridgeConnection(saved)
                        connection = saved
                        code = ""
                        connectionEditor = false
                    } }) { Text("使用此连接") }
                }, dismissButton = { TextButton(onClick = { connectionEditor = false }) { Text("取消") } })
        }
        return
    }
    SectionBox {
        Text(connected.account.email, style = MaterialTheme.typography.titleMedium)
        Text(connected.account.device.name, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row {
            TextButton(onClick = { action { refresh() } }, enabled = !busy) { Text("刷新") }
            TextButton(onClick = { action {
                serviceAttempt { DeviceBridge(connected).logout() }
                val signedOut = connected.copy(account = connected.account.copy(token = ""))
                vm.saveBridgeConnection(signedOut)
                connection = signedOut
                devices = emptyList()
                tasks = emptyList()
                target = ""
            } }, enabled = !busy && running == null) { Text("退出账号") }
        }
    }
    SectionBox {
        Text("把任务发给设备", style = MaterialTheme.typography.titleMedium)
        Box {
            OutlinedButton(onClick = { choose = true }, enabled = devices.isNotEmpty()) {
                Text(devices.firstOrNull { it.id == target }?.name ?: "选择目标设备")
            }
            DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
                devices.forEach { device ->
                    val online = System.currentTimeMillis() - device.seenAt < 30_000
                    DropdownMenuItem(text = { Text("${device.name} · ${if (online) "在线" else "离线"}") },
                        onClick = { target = device.id; choose = false })
                }
            }
        }
        if (devices.isEmpty()) Text("在另一台设备登录相同账号后即可选择。")
        OutlinedTextField(prompt, { prompt = it.take(3000) }, label = { Text("任务") }, modifier = Modifier.fillMaxWidth(),
            minLines = 2, maxLines = 4)
        Button(onClick = { action {
            DeviceBridge(connected).send(target, prompt); prompt = ""; refresh()
        } }, enabled = !busy && devices.any { it.id == target } && prompt.isNotBlank()) { Text("发给设备") }
    }
    Text("跨设备任务", style = MaterialTheme.typography.titleMedium)
    if (tasks.isEmpty()) Text("暂无任务")
    tasks.take(35).forEach { task ->
        SectionBox {
            val received = task.target == connected.account.device.id
            Text("${if (received) "收到" else "发出"} · ${relayStatus(task.status)}", color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge)
            Text(task.prompt)
            if (task.result.isNotBlank()) androidx.compose.foundation.text.selection.SelectionContainer { Text(task.result) }
            if (received && task.status == "pending") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { approvedScopes = emptySet(); confirm = task }, enabled = !busy && running == null) { Text("同意并执行") }
                    TextButton(onClick = { action { DeviceBridge(connected).transition(task.id, "reject"); refresh() } },
                        enabled = !busy && running == null) { Text("拒绝") }
                }
            }
        }
    }
    confirm?.let { task ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("执行跨设备任务？") },
            text = {
                Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    Text("用本机模型执行，回答会经服务器返回发起设备。需要时可为本次任务授权以下能力。")
                    BridgeScope.entries.forEach { scope ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = scope in approvedScopes, onCheckedChange = { checked ->
                                approvedScopes = if (checked) approvedScopes + scope else approvedScopes - scope
                            })
                            Text(scope.title)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = {
                confirm = null
                vm.acceptBridgeTask(task, connected, activity, approvedScopes)
            }) { Text("执行") } }, dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } })
    }
}
private fun relayStatus(status: String) = when (status) {
    "pending" -> "待接收"
    "running" -> "处理中"
    "done" -> "已完成"
    "failed" -> "失败"
    "rejected" -> "已拒绝"
    "expired" -> "已过期"
    else -> status
}
