package ai.andmore.ui

import ai.andmore.MainActivity
import ai.andmore.agent.serviceAttempt
import ai.andmore.agent.serviceMessage
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun LocalLinuxSettings(activity: MainActivity) {
    val linux = activity.linux
    var state by remember { mutableStateOf(linux.status()) }
    var command by rememberSaveable { mutableStateOf("uname -a; cat /etc/os-release") }
    var result by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<Job?>(null) }
    var remove by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun work(label: String, action: suspend () -> Unit) {
        if (pending?.isActive == true) return
        pending = scope.launch {
            progress = label
            problem = null
            try {
                serviceAttempt { action() }.onFailure { problem = serviceMessage(it) }
            } finally {
                state = linux.status()
                progress = null
            }
        }
    }
    ControlHeader("本机 Linux", "管理 Alpine 环境与命令输出。", Icons.Outlined.Terminal)
    SectionBox {
        Text("Alpine Linux · PRoot", style = MaterialTheme.typography.titleMedium)
        Text(when { !state.supported -> "当前设备不支持该运行环境"
            state.installed -> "已安装"; else -> "首次安装下载约 4 MB，需要至少 75 MB 可用空间" })
        if (!state.installed && state.supported) Button(onClick = {
            work("正在准备安装") { linux.install { detail -> progress = detail } }
        }, enabled = progress == null) { Text("安装 Linux") }
        if (state.installed) {
            Text(if (state.toolsReady) "已备好 Bash、curl、Git、jq、Nano、Zip 和 Unzip" else "常用工具尚未安装",
                style = MaterialTheme.typography.bodySmall)
            if (!state.toolsReady || state.toolsIssue != null) OutlinedButton(onClick = {
                work("正在安装 Linux 常用工具") { linux.installTools() }
            }, enabled = progress == null) { Text(if (state.toolsIssue == null) "补齐常用工具" else "重试补齐") }
            state.toolsIssue?.takeUnless { it == problem }?.let { detail ->
                SelectionContainer { Text(detail, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("允许 Agent 执行预设检查", Modifier.padding(top = 12.dp))
                Switch(checked = state.agentEnabled, onCheckedChange = { linux.setAgent(it); state = linux.status() },
                    enabled = progress == null)
            }
            Text("命令运行在 Andmore 的权限范围内。请只运行你信任的命令和脚本。", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(command, { command = it.take(2000) }, label = { Text("Linux 命令") },
                modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { work("Linux 命令执行中") {
                    result = ""
                    val output = linux.manual(command)
                    result = "退出码 ${output.exit}\n${output.text}".trimEnd()
                } }, enabled = progress == null && command.isNotBlank()) { Text("运行") }
                TextButton(onClick = { remove = true }, enabled = progress == null) { Text("卸载环境") }
            }
        }
        progress?.let { status ->
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(status)
            TextButton(onClick = { pending?.cancel() }) { Text("取消") }
        }
        problem?.let { SelectionContainer { Text(it, color = MaterialTheme.colorScheme.error) } }
        if (result.isNotBlank()) Surface(shape = andmoreTokens.radius(-6),
            color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
            SelectionContainer(Modifier.padding(andmoreTokens.space(12))) {
                Text(result, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
            }
        }
    }
    if (remove) AlertDialog(onDismissRequest = { remove = false }, title = { Text("卸载 Linux 环境？") },
        text = { Text("这会移除 Linux 工作区和其中的文件。") },
        confirmButton = { TextButton(onClick = {
            remove = false
            work("正在卸载") { linux.remove(); result = "" }
        }) { Text("卸载") } }, dismissButton = { TextButton(onClick = { remove = false }) { Text("取消") } })
}
