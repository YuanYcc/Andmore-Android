package ai.andmore.ui

import ai.andmore.*
import ai.andmore.agent.Http
import ai.andmore.agent.serviceMessage
import ai.andmore.store.Memory
import ai.andmore.store.Profile
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.util.Locale

private val sections = linkedMapOf("models" to "模型", "plugins" to "插件", "memory" to "记忆", "permissions" to "权限")
private val rounded = RoundedCornerShape(20.dp)

@Composable
fun SettingsScreen(section: String, state: UiState, vm: AndmoreViewModel, activity: MainActivity,
                   navigate: (String) -> Unit, close: () -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 850.dp).fillMaxWidth().height(58.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回对话") }
            Text("设置", style = MaterialTheme.typography.titleLarge)
        }
        Row(Modifier.widthIn(max = 850.dp).fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            sections.forEach { (id, title) ->
                FilterChip(selected = id == section, onClick = { navigate(id) }, label = { Text(title) })
            }
        }
        key(section) {
            Column(Modifier.widthIn(max = 850.dp).fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp).padding(top = 13.dp, bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp)) {
                when (section) {
                    "models" -> ModelSettings(state, vm)
                    "plugins" -> PluginSettings(state, vm, activity)
                    "memory" -> MemorySettings(state, vm)
                    "permissions" -> PermissionSettings(state, activity)
                }
            }
        }
    }
}

@Composable
private fun ModelSettings(state: UiState, vm: AndmoreViewModel) {
    val profile = state.profile
    Text("模型连接", style = MaterialTheme.typography.headlineMedium)
    Text("选择服务，填写支持流式工具调用的模型名称。图片和屏幕分析需要模型支持视觉输入。",
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        state.preferences.profiles.forEach {
            FilterChip(it.id == profile.id, { vm.updatePreferences { p -> p.copy(active = it.id) } }, { Text(it.name) })
        }
    }
    key(profile.id) { ProfileForm(profile, "model.${profile.id}" in state.configured, vm) }
    Text("外观", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        listOf("系统", "浅色", "深色").forEach { theme ->
            FilterChip(state.preferences.theme == theme, onClick = { vm.updatePreferences { it.copy(theme = theme) } },
                label = { Text(theme) })
        }
    }
}

@Composable
private fun ProfileForm(profile: Profile, hasKey: Boolean, vm: AndmoreViewModel) {
    var base by rememberSaveable(profile.id) { mutableStateOf(profile.base) }
    var model by rememberSaveable(profile.id) { mutableStateOf(profile.model) }
    var apiKey by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf(false) }
    SectionBox {
        StatusText(if (hasKey && profile.base.isNotBlank() && profile.model.isNotBlank()) "已配置" else "未配置")
        OutlinedTextField(base, { base = it }, label = { Text("API Base URL") }, modifier = Modifier.fillMaxWidth(),
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        OutlinedTextField(model, { model = it }, label = { Text("模型名称") }, modifier = Modifier.fillMaxWidth(),
            singleLine = true)
        OutlinedTextField(apiKey, { apiKey = it }, label = { Text(if (hasKey) "输入以替换 API Key" else "API Key") },
            modifier = Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = base.isNotBlank() && model.isNotBlank(), onClick = {
                vm.saveProfile(profile.copy(base = base.trim(), model = model.trim()), apiKey)
                apiKey = ""
            }) { Text("保存模型") }
            if (hasKey) TextButton(onClick = { remove = true }) { Text("清除密钥") }
        }
    }
    if (remove) ConfirmDelete("清除模型密钥？", { remove = false }) { vm.saveSecret("model.${profile.id}", ""); remove = false }
}

@Composable
private fun PluginSettings(state: UiState, vm: AndmoreViewModel, activity: MainActivity) {
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    Text("服务插件", style = MaterialTheme.typography.headlineMedium)
    Text("服务密钥保存在本机。开启查询前请核对服务配额与计费设置。",
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    plugins.forEach { plugin ->
        val enabled = plugin.id !in state.preferences.disabled
        val status = if (!enabled) "已关闭" else when (plugin.id) {
            "maps" -> {
                val id = if (state.preferences.map == "高德地图") "amap" else "google_maps"
                "${state.preferences.map} · ${if (id in state.configured) "已配置" else "未配置"}"
            }
            "steam" -> if ("steam" in state.configured && state.preferences.steamId.matches(Regex("[0-9]{17}")))
                "商店可用 · 已关联游戏库" else "商店可用 · 游戏库未关联"
            "bilibili" -> if ("brave" in state.configured && "web" !in state.preferences.disabled) "视频索引 · 直播跳转" else "平台跳转 · 未配置搜索索引"
            "food" -> "地图与屏幕分析"
            else -> if (plugin.keys.all { it.first in state.configured }) "已配置" else "未配置"
        }
        SectionBox {
            Row(Modifier.fillMaxWidth().clickable { expanded = if (expanded == plugin.id) null else plugin.id },
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(plugin.title, style = MaterialTheme.typography.titleMedium)
                    StatusText(status)
                }
                Switch(enabled, onCheckedChange = { checked ->
                    vm.updatePreferences { p -> p.copy(disabled = if (checked) p.disabled - plugin.id else p.disabled + plugin.id) }
                }, modifier = Modifier.padding(end = 6.dp))
                Icon(if (expanded == plugin.id) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, "插件详情")
            }
            if (expanded == plugin.id) {
                Text(plugin.description, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                if (plugin.id == "maps") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Google Maps", "高德地图").forEach { map ->
                            FilterChip(state.preferences.map == map, { vm.updatePreferences { it.copy(map = map) } }, { Text(map) })
                        }
                    }
                }
                if (plugin.id == "steam") SteamSettings(state, vm, activity)
                if (plugin.id == "web") {
                    var url by rememberSaveable { mutableStateOf(state.preferences.searchBase) }
                    OutlinedTextField(url, { url = it }, label = { Text("Brave 兼容搜索地址") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true)
                    TextButton(onClick = {
                        runCatching { Http.endpoint(url.trim()) }.onSuccess {
                            vm.updatePreferences { it.copy(searchBase = url.trim()) }; vm.notice("已保存搜索地址")
                        }.onFailure { vm.notice(serviceMessage(it)) }
                    }) { Text("保存搜索地址") }
                }
                plugin.keys.forEach { (id, label) -> key(id) { SecretField(id, label, id in state.configured, vm) } }
            }
        }
    }
}

@Composable
private fun SteamSettings(state: UiState, vm: AndmoreViewModel, activity: MainActivity) {
    var id by rememberSaveable { mutableStateOf(state.preferences.steamId) }
    var region by rememberSaveable { mutableStateOf(state.preferences.country) }
    OutlinedTextField(id, { id = it.filter(Char::isDigit).take(17) }, label = { Text("SteamID64（17 位）") },
        modifier = Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    OutlinedTextField(region, { region = it.uppercase(Locale.ROOT).filter(Char::isLetter).take(2) },
        label = { Text("商店地区（如 HK、US、JP）") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        OutlinedButton(onClick = {
            if ((id.isBlank() || id.length == 17) && region in Locale.getISOCountries()) {
                vm.updatePreferences { it.copy(steamId = id, country = region) }
                vm.notice(if (id.isBlank()) "已保存商店地区" else "已保存本地 Steam 账号关联")
            } else vm.notice("请检查 SteamID64 和两位地区代码")
        }) { Text("保存关联") }
        TextButton(onClick = { activity.openFromUser("https://steamcommunity.com/my/") }) { Text("打开 Steam 个人资料") }
    }
}

@Composable
private fun SecretField(id: String, label: String, hasKey: Boolean, vm: AndmoreViewModel) {
    var value by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf(false) }
    OutlinedTextField(value, { value = it }, label = { Text(label) },
        placeholder = if (hasKey) ({ Text("已配置，输入新值替换") }) else null,
        modifier = Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = value.isNotBlank(), onClick = { vm.saveSecret(id, value); value = ""; vm.notice("已保存 $label") }) {
            Text("保存")
        }
        if (hasKey) TextButton(onClick = { remove = true }) { Text("清除") }
    }
    if (remove) ConfirmDelete("清除 $label？", { remove = false }) { vm.saveSecret(id, ""); remove = false }
}

@Composable
private fun MemorySettings(state: UiState, vm: AndmoreViewModel) {
    var draft by remember { mutableStateOf<Memory?>(null) }
    var delete by remember { mutableStateOf<Memory?>(null) }
    Text("本地记忆", style = MaterialTheme.typography.headlineMedium)
    SectionBox {
        ToggleRow("在对话中使用记忆", "开启时会把你保存的偏好发给当前模型。", state.preferences.memory) {
            vm.updatePreferences { prefs -> prefs.copy(memory = it) }
        }
        HorizontalDivider()
        ToggleRow("检索相关历史", "允许在新问题中引用本机保存的旧对话。", state.preferences.recall,
            state.preferences.memory) {
            vm.updatePreferences { prefs -> prefs.copy(recall = it) }
        }
    }
    Button(onClick = { draft = Memory("游戏偏好", "") }) {
        Icon(Icons.Outlined.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(5.dp)); Text("添加记忆")
    }
    if (state.memories.isEmpty()) Text("还没有保存的偏好", color = MaterialTheme.colorScheme.onSurfaceVariant)
    state.memories.forEach {
        SectionBox {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    StatusText(it.category)
                    Text(it.text, style = MaterialTheme.typography.bodyLarge)
                }
                IconButton(onClick = { draft = it }) { Icon(Icons.Outlined.Edit, "修改记忆") }
                IconButton(onClick = { delete = it }) { Icon(Icons.Outlined.DeleteOutline, "删除记忆") }
            }
        }
    }
    draft?.let { entry ->
        var category by remember(entry.id) { mutableStateOf(entry.category) }
        var value by remember(entry.id) { mutableStateOf(entry.text) }
        val categories = listOf("游戏偏好", "常用平台", "饮食偏好", "搜索条件", "自定义")
        AlertDialog(onDismissRequest = { draft = null }, title = { Text("编辑记忆") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                categories.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { FilterChip(category == it, { category = it }, { Text(it) }) }
                    }
                }
                OutlinedTextField(value, { value = it.take(600) }, label = { Text("保存的信息") },
                    modifier = Modifier.fillMaxWidth(), maxLines = 6)
            }
        }, confirmButton = {
            Button(enabled = value.isNotBlank(), onClick = { vm.editMemory(entry.copy(category = category, text = value.trim())); draft = null }) {
                Text("保存")
            }
        }, dismissButton = { TextButton(onClick = { draft = null }) { Text("取消") } })
    }
    delete?.let { entry -> ConfirmDelete("删除该条记忆？", { delete = null }) { vm.deleteMemory(entry.id); delete = null } }
}

@Composable
private fun PermissionSettings(state: UiState, activity: MainActivity) {
    Text("手机权限", style = MaterialTheme.typography.headlineMedium)
    SectionBox {
        Text("定位", style = MaterialTheme.typography.titleMedium)
        StatusText(if (state.locationAllowed) "已授权" else "未授权")
        Text("用于当前请求中的附近查询和路线规划。可在 Android 设置里切换精确或大致定位。")
        OutlinedButton(onClick = if (state.locationAllowed) activity::openSettings else activity::allowLocation) {
            Text(if (state.locationAllowed) "管理定位权限" else "授权定位")
        }
    }
    SectionBox {
        Text("屏幕共享", style = MaterialTheme.typography.titleMedium)
        StatusText(if (state.notificationsAllowed) "通知已授权" else "通知未授权")
        Text("每次共享都由 Android 请求授权。连续模式可从通知或应用中停止。")
        OutlinedButton(onClick = if (state.notificationsAllowed) activity::openSettings else activity::allowNotifications) {
            Text(if (state.notificationsAllowed) "管理通知权限" else "授权通知")
        }
    }
    SectionBox {
        Text("图片选择", style = MaterialTheme.typography.titleMedium)
        Text("系统照片选择器只提供你主动选择的图片。")
    }
    TextButton(onClick = activity::openSettings) { Text("打开 Android 应用权限设置") }
}

@Composable
private fun ToggleRow(title: String, detail: String, checked: Boolean, enabled: Boolean = true, toggle: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, toggle, enabled = enabled)
    }
}

@Composable
private fun SectionBox(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = rounded, color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
private fun StatusText(value: String) {
    Text(value, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun ConfirmDelete(title: String, cancel: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = cancel, title = { Text(title) },
        confirmButton = { TextButton(onClick = confirm) { Text("确认") } },
        dismissButton = { TextButton(onClick = cancel) { Text("取消") } })
}
