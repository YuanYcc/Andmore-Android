package ai.andmore.ui

import ai.andmore.AndmoreViewModel
import ai.andmore.MainActivity
import ai.andmore.control.PhoneSkill
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun PhoneSkillSettings(vm: AndmoreViewModel, activity: MainActivity) {
    val skills by vm.phoneSkills.collectAsStateWithLifecycle()
    val task by vm.phoneControl.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadPhoneSkills() }
    Text("手机技能", style = MaterialTheme.typography.headlineMedium)
    if (!state.preferences.memory || state.privateMode) {
        Text("当前暂停生成草稿。可以在记忆设置中开启，或退出临时对话。")
    } else if (skills.isEmpty()) {
        Text("完成一次手机操控后，已观察到的操作会在这里生成草稿。")
    }
    task.step.takeIf { it.isNotBlank() }?.let { step ->
        SectionBox {
            Text(step, style = MaterialTheme.typography.titleMedium)
            task.answer?.takeIf { it.isNotBlank() }?.let { Text(it) }
            task.issue?.let { Text("Error ID ${it.id}", color = MaterialTheme.colorScheme.error) }
            if (task.active) OutlinedButton(onClick = vm::stopPhoneControl) { Text("停止") }
        }
    }
    skills.forEach { skill ->
        key(skill.id) { SkillRow(skill, task.active, edit = { title, enabled ->
            vm.editPhoneSkill(skill.id, title, enabled)
        }, replay = { vm.replayPhoneSkill(activity, skill.id) }, delete = { vm.deletePhoneSkill(skill.id) }) }
    }
}

@Composable
private fun SkillRow(skill: PhoneSkill, active: Boolean, edit: (String, Boolean) -> Unit, replay: () -> Unit, delete: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    var title by remember(skill.title) { mutableStateOf(skill.title) }
    var confirmDelete by remember { mutableStateOf(false) }
    SectionBox {
        Text(skill.title, style = MaterialTheme.typography.titleMedium)
        Text("${skill.app} · ${skill.steps.size} 步 · " +
            when { skill.enabled -> "已启用"; skill.canReplay -> "待试跑"; else -> "操作历史" },
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        skill.lastResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "查看草稿") }
            if (skill.enabled) Button(onClick = replay, enabled = !active) { Text("运行技能") }
        }
        if (expanded) {
            OutlinedTextField(title, { title = it.take(64) }, singleLine = true,
                label = { Text("技能名称") }, modifier = Modifier.fillMaxWidth())
            if (title != skill.title) TextButton(onClick = { edit(title, skill.enabled) }, enabled = title.isNotBlank()) { Text("保存名称") }
            skill.steps.forEachIndexed { index, step ->
                val action = when (step.action) {
                    "click" -> "点击导航"
                    "toggle" -> if (step.checked == true) "核对并开启" else "核对并关闭"
                    "scroll" -> if (step.direction == "up") "向上滚动" else "向下滚动"
                    "type" -> "填写输入框"
                    "back" -> "返回上一页"
                    else -> "其余步骤超出草稿容量"
                }
                Text("${index + 1}. $action${if (step.replayable) "" else " · 仅记录"}",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (skill.canReplay) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("允许从此处回放", modifier = Modifier.padding(top = 13.dp))
                    Switch(checked = skill.enabled, onCheckedChange = { edit(title, it) }, enabled = !active)
                }
            } else Text("这份草稿包含无法安全自动回放的步骤。", style = MaterialTheme.typography.bodySmall)
            if (confirmDelete) {
                Row {
                    TextButton(onClick = delete, enabled = !active) { Text("确认删除") }
                    TextButton(onClick = { confirmDelete = false }) { Text("取消") }
                }
            } else TextButton(onClick = { confirmDelete = true }, enabled = !active) { Text("删除草稿") }
        }
    }
}
