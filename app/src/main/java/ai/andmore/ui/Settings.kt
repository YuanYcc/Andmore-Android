package ai.andmore.ui

import ai.andmore.*
import ai.andmore.agent.Http
import ai.andmore.agent.serviceAttempt
import ai.andmore.auth.CHATGPT_PROFILE
import ai.andmore.auth.ModelChoice
import ai.andmore.agent.serviceMessage
import ai.andmore.device.textReadMiB
import ai.andmore.device.textReadOptionsMiB
import ai.andmore.store.Memory
import ai.andmore.store.Profile
import ai.andmore.tools.SearchProvider
import ai.andmore.tools.searchAddress
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import kotlinx.coroutines.launch

private val sections = linkedMapOf("models" to "模型", "control" to "手机控制", "plugins" to "插件",
    "devices" to "设备连接", "memory" to "记忆", "permissions" to "权限", "automation" to "自动任务", "skills" to "技能", "linux" to "Linux")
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
        Row(Modifier.widthIn(max = 850.dp).fillMaxWidth().padding(horizontal = 16.dp).horizontalScroll(rememberScrollState()),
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
                    "models" -> ModelSettings(state, vm, activity)
                    "control" -> PhoneControlSettings(state, vm, activity)
                    "skills" -> PhoneSkillSettings(vm, activity)
                    "linux" -> LocalLinuxSettings(activity)
                    "devices" -> DeviceBridgeSettings(vm, activity)
                    "plugins" -> PluginSettings(state, vm, activity)
                    "memory" -> MemorySettings(state, vm)
                    "permissions" -> PermissionSettings(state, vm, activity)
                    "automation" -> AutomationSettingsScreen(state, vm, activity)
                }
            }
        }
    }
}

@Composable
private fun ModelSettings(state: UiState, vm: AndmoreViewModel, activity: MainActivity) {
    val profile = state.profile
    val subscription = profile.id == CHATGPT_PROFILE
    var lastApi by rememberSaveable {
        mutableStateOf(if (subscription) state.preferences.profiles.firstOrNull(state::profileReady)?.id
            ?: state.preferences.profiles.first().id else profile.id)
    }
    var draftId by rememberSaveable { mutableStateOf<String?>(null) }
    var draftProvider by rememberSaveable { mutableStateOf("compatible") }
    Text("模型连接", style = MaterialTheme.typography.headlineMedium)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(subscription, { vm.updatePreferences { it.copy(active = CHATGPT_PROFILE) } },
            { Text("ChatGPT 订阅") })
        FilterChip(!subscription, { vm.updatePreferences { it.copy(active = lastApi) } },
            { Text("API Key") })
    }
    if (subscription) {
        ChatGptSettings(state, vm, activity)
    } else {
        Text("选择 API 服务和模型。图片和屏幕分析需要视觉模型。",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            state.preferences.profiles.forEach { apiProfile ->
                FilterChip(draftId == null && apiProfile.id == profile.id, {
                    draftId = null
                    lastApi = apiProfile.id
                    vm.updatePreferences { p -> p.copy(active = apiProfile.id) }
                }, { Text(apiProfile.name) })
            }
            AssistChip(onClick = { draftId = java.util.UUID.randomUUID().toString() }, label = { Text("＋ 新增 API 配置") })
        }
        val creating = draftId
        if (creating == null) key(profile.id) { ProfileForm(profile, "model.${profile.id}" in state.configured, vm) }
        else {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ai.andmore.store.Preferences.defaultProfiles.forEach { template ->
                    FilterChip(draftProvider == template.id, { draftProvider = template.id }, { Text(template.name) })
                }
            }
            val draft = ai.andmore.store.Preferences.defaultProfiles.first { it.id == draftProvider }.copy(id = creating, name = "")
            key(creating, draftProvider) { ProfileForm(draft, false, vm) { draftId = null; lastApi = creating } }
            TextButton(onClick = { draftId = null }) { Text("取消新增") }
        }
    }
    Text("外观", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        listOf("系统", "浅色", "深色").forEach { theme ->
            FilterChip(state.preferences.theme == theme, onClick = { vm.updatePreferences { it.copy(theme = theme) } },
                label = { Text(theme) })
        }
    }
}

@Composable
private fun ChatGptSettings(state: UiState, vm: AndmoreViewModel, activity: MainActivity) {
    val selected = state.chatGptAccount
    var accountMenu by remember { mutableStateOf(false) }
    var askSignOut by remember { mutableStateOf(false) }
    LaunchedEffect(selected?.clientId, selected?.planAllowed) {
        if (selected?.planAllowed == true && state.chatGptModelOwner != selected.clientId) vm.reloadChatGptModels()
    }
    SectionBox {
        Text("ChatGPT 账号", style = MaterialTheme.typography.titleMedium)
        Text("授权后，符合条件的模型请求会计入你的 ChatGPT 套餐。", style = MaterialTheme.typography.bodyMedium)
        Box {
            if (state.chatGptIdentities.isNotEmpty()) {
                OutlinedButton(onClick = { accountMenu = true }, enabled = !state.chatGptBusy) {
                    Text(selected?.label ?: "选择已保存的账号", modifier = Modifier.weight(1f, fill = false))
                    Icon(Icons.Outlined.ExpandMore, "展开账号列表")
                }
            }
            DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }) {
                state.chatGptIdentities.forEach { entry ->
                    DropdownMenuItem(text = { Text(entry.label) }, onClick = {
                        accountMenu = false
                        if (entry.signedIn) vm.selectChatGptAccount(entry.clientId) else activity.connectChatGpt(entry.clientId)
                    })
                }
            }
        }
        if (state.chatGptSigningIn) {
            Text("请在系统浏览器完成授权，然后返回 Andmore AI。", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = vm::cancelChatGptSignIn) { Text("取消登录") }
        } else {
            when {
                selected == null -> Button(onClick = { activity.connectChatGpt() }, enabled = !state.chatGptBusy) {
                    Text("Continue with ChatGPT")
                }
                !selected.signedIn -> Button(onClick = { activity.connectChatGpt(selected.clientId) }, enabled = !state.chatGptBusy) {
                    Text("Continue with ChatGPT")
                }
                !selected.planAllowed -> {
                    Text("已登录 · 套餐调用未授权", style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = { activity.connectChatGpt(selected.clientId) }, enabled = !state.chatGptBusy) {
                        Text("重新授权")
                    }
                }
                else -> {
                    Text("已连接 ChatGPT 套餐", style = MaterialTheme.typography.bodyMedium)
                    ModelPicker(state.chatGptModels, selected.model, !state.chatGptBusy,
                        selectedLabel = state.chatGptModelName, onPick = vm::selectChatGptModel)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = vm::reloadChatGptModels,
                            enabled = !state.chatGptBusy && !state.chatGptCatalogLoading) {
                            Text(if (state.chatGptBusy || state.chatGptCatalogLoading) "正在读取模型…" else "刷新模型")
                        }
                        TextButton(onClick = { activity.connectChatGpt(selected.clientId) }, enabled = !state.chatGptBusy) {
                            Text("重新授权")
                        }
                    }
                    TextButton(onClick = { activity.openFromUser("https://chatgpt.com/settings/usage") }) {
                        Text("查看 ChatGPT 用量")
                    }
                }
            }
            if (selected != null) TextButton(onClick = { activity.connectChatGpt() }, enabled = !state.chatGptBusy) {
                Text("添加 ChatGPT 账号")
            }
            if (selected?.signedIn == true) TextButton(onClick = { askSignOut = true }, enabled = !state.chatGptBusy) {
                Text("退出 ChatGPT")
            }
        }
    }
    if (askSignOut && selected != null) {
        AlertDialog(onDismissRequest = { askSignOut = false }, title = { Text("退出当前 ChatGPT 账号？") },
            confirmButton = { TextButton(onClick = { askSignOut = false; vm.signOutChatGpt(selected.clientId) }) { Text("退出") } },
            dismissButton = { TextButton(onClick = { askSignOut = false }) { Text("取消") } })
    }
}

@Composable
internal fun ModelPicker(options: List<ModelChoice>, selected: String, enabled: Boolean,
                         selectedLabel: String = "", onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val summary = selectedLabel.ifBlank { options.firstOrNull { it.id == selected }?.label ?: selected }
    OutlinedButton(onClick = { query = ""; open = true }, enabled = enabled && options.isNotEmpty(),
        modifier = Modifier.fillMaxWidth()) {
        Text(summary.ifBlank { "选择模型" }, modifier = Modifier.weight(1f), maxLines = 2)
        Icon(Icons.Outlined.ExpandMore, "展开模型列表")
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("选择调用的模型") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (options.size > 12) OutlinedTextField(query, { query = it }, label = { Text("搜索模型") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                val filtered = options.filter { it.label.contains(query, true) || it.id.contains(query, true) }
                if (filtered.isEmpty()) Text("没有匹配的模型")
                else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(filtered, key = { it.id }) { option ->
                        ListItem(
                            headlineContent = { Text(option.label) },
                            supportingContent = if (option.id != option.label) ({ Text(option.id) }) else null,
                            leadingContent = { RadioButton(option.id == selected, onClick = null) },
                            modifier = Modifier.clickable { onPick(option.id); open = false }
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("关闭") } }
    )
}

@Composable
private fun ProfileForm(profile: Profile, hasKey: Boolean, vm: AndmoreViewModel, onSaved: () -> Unit = {}) {
    var name by rememberSaveable(profile.id, profile.name) { mutableStateOf(profile.name) }
    var base by rememberSaveable(profile.id) { mutableStateOf(profile.base) }
    var model by rememberSaveable(profile.id) { mutableStateOf(profile.model) }
    var apiKey by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf(false) }
    var available by remember { mutableStateOf<List<ModelChoice>>(emptyList()) }
    var streamUsage by rememberSaveable(profile.id) { mutableStateOf(profile.streamUsage) }
    var probeResult by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    SectionBox {
        StatusText(if (hasKey && profile.base.isNotBlank() && profile.model.isNotBlank()) "已配置" else "未配置")
        OutlinedTextField(name, { name = it.take(42) }, label = { Text("配置名称") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(base, { base = it; available = emptyList() }, label = { Text("API Base URL") }, modifier = Modifier.fillMaxWidth(),
            enabled = !loading, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        OutlinedTextField(model, { model = it }, label = { Text("模型名称") }, modifier = Modifier.fillMaxWidth(),
            singleLine = true)
        OutlinedTextField(apiKey, { apiKey = it; available = emptyList() }, label = { Text(if (hasKey) "输入以替换 API Key" else "API Key") },
            modifier = Modifier.fillMaxWidth(), enabled = !loading, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        if (available.isNotEmpty()) ModelPicker(available, model, !loading) { model = it }
        TextButton(onClick = {
            val address = base
            val credential = apiKey
            loading = true
            scope.launch {
                try {
                    serviceAttempt { vm.loadApiModels(profile, address, credential) }
                        .onSuccess { models -> available = models }
                        .onFailure { vm.notice(serviceMessage(it)) }
                } finally { loading = false }
            }
        }, enabled = !loading && base.isNotBlank() && (apiKey.isNotBlank() || hasKey)) {
            Text(if (loading) "正在读取模型…" else "查询可用模型")
        }
        if (profile.provider == "兼容") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("请求流式用量", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(streamUsage, { streamUsage = it }, enabled = !loading)
            }
        }
        TextButton(onClick = {
            val proposed = profile.copy(model = model.trim(), streamUsage = streamUsage)
            val address = base
            val credential = apiKey
            loading = true
            probeResult = null
            scope.launch {
                try {
                    probeResult = serviceAttempt { vm.testApiConnection(proposed, address, credential) }
                        .fold({ it }, ::serviceMessage)
                } finally { loading = false }
            }
        }, enabled = !loading && base.isNotBlank() && model.isNotBlank() && (apiKey.isNotBlank() || hasKey)) {
            Text("测试连接和工具（可能计费）")
        }
        probeResult?.let { StatusText(it) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !loading && name.isNotBlank() && base.isNotBlank() && model.isNotBlank(), onClick = {
                val catalogChoice = available.firstOrNull { it.id == model.trim() }
                val unchanged = base.trim() == profile.base && model.trim() == profile.model && apiKey.isBlank()
                val declared = if (catalogChoice != null) catalogChoice.reasoning else profile.declaredReasoning.takeIf { unchanged }
                if (vm.saveProfile(profile.copy(name = name, base = base.trim(), model = model.trim(),
                        streamUsage = streamUsage, declaredReasoning = declared), apiKey)) {
                    apiKey = ""
                    onSaved()
                }
            }) { Text("保存配置") }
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
    val selectedSearch = state.preferences.searchProvider
    fun searchConfigured(provider: SearchProvider) =
        provider.keyId in state.configured && state.preferences.searchAddress(provider).isNotBlank()
    val searchReady = searchConfigured(selectedSearch) ||
        state.preferences.searchFallback && searchConfigured(selectedSearch.other)
    plugins.forEach { plugin ->
        val enabled = plugin.id !in state.preferences.disabled
        val status = if (!enabled) "已关闭" else when (plugin.id) {
            "maps" -> {
                val id = if (state.preferences.map == "高德地图") "amap" else "google_maps"
                "${state.preferences.map} · ${if (id in state.configured) "已配置" else "未配置"}"
            }
            "steam" -> if ("steam" in state.configured && state.preferences.steamId.matches(Regex("[0-9]{17}")))
                "商店可用 · 已关联游戏库" else "商店可用 · 游戏库未关联"
            "web" -> "${selectedSearch.label} · ${when {
                searchConfigured(selectedSearch) -> "已配置"
                searchReady -> "备用供应商已配置"
                else -> "未配置"
            }}"
            "bilibili" -> if (searchReady && "web" !in state.preferences.disabled) "视频索引 · 直播跳转" else "平台跳转 · 未配置搜索索引"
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
                if (plugin.id == "web") SearchSettings(state, vm)
                else plugin.keys.forEach { (id, label) -> key(id) { SecretField(id, label, id in state.configured, vm) } }
            }
        }
    }
}

@Composable
private fun SearchSettings(state: UiState, vm: AndmoreViewModel) {
    val prefs = state.preferences
    val primary = prefs.searchProvider
    val backup = primary.other
    var showBackup by rememberSaveable(primary) { mutableStateOf(false) }
    Text("主搜索供应商", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SearchProvider.entries.forEach { provider ->
            FilterChip(primary == provider,
                { vm.updatePreferences { it.copy(searchProvider = provider) } }, { Text(provider.label) })
        }
    }
    key(primary) { SearchProviderSettings(primary, state, vm) }
    HorizontalDivider()
    ToggleRow("搜索失败时自动切换", "主查询失败时，将同一搜索词发给已配置的备用供应商。",
        prefs.searchFallback) { enabled -> vm.updatePreferences { it.copy(searchFallback = enabled) } }
    val backupStatus = if (backup.keyId in state.configured && prefs.searchAddress(backup).isNotBlank()) "已配置" else "未配置"
    PanelLink(if (showBackup) "收起备用配置" else "配置备用供应商", "${backup.label} · $backupStatus") {
        showBackup = !showBackup
    }
    if (showBackup) key(backup) { SearchProviderSettings(backup, state, vm) }
}

@Composable
private fun SearchProviderSettings(provider: SearchProvider, state: UiState, vm: AndmoreViewModel) {
    val saved = state.preferences.searchAddress(provider)
    var address by rememberSaveable(saved) { mutableStateOf(saved.ifBlank { provider.defaultAddress }) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val hasKey = provider.keyId in state.configured
    HorizontalDivider()
    Text("${provider.label} 配置", style = MaterialTheme.typography.titleSmall)
    OutlinedTextField(address, { address = it.filterNot(Char::isISOControl) }, label = { Text("${provider.label} API 地址") },
        placeholder = { Text(provider.defaultAddress) }, modifier = Modifier.fillMaxWidth(), maxLines = 2,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    if (address != provider.defaultAddress) {
        TextButton(onClick = { address = provider.defaultAddress }) { Text("填入默认地址") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(enabled = address.trim() != saved, onClick = {
            runCatching { Http.endpoint(address.trim()) }.onSuccess {
                vm.updatePreferences {
                    if (provider == SearchProvider.BRAVE) it.copy(searchBase = address.trim())
                    else it.copy(parallelSearchBase = address.trim())
                }
                vm.notice("已保存 ${provider.label} 地址")
            }.onFailure { vm.notice(serviceMessage(it)) }
        }) { Text("保存地址") }
        TextButton(enabled = !testing && hasKey && address.trim() == saved, onClick = {
            scope.launch {
                testing = true
                try {
                    serviceAttempt { vm.testSearchProvider(provider) }
                        .onSuccess { vm.notice(it) }
                        .onFailure { vm.notice("${provider.label} · ${serviceMessage(it)}") }
                } finally {
                    testing = false
                }
            }
        }) { Text(if (testing) "测试中…" else "测试连接") }
    }
    SecretField(provider.keyId, "${provider.label} API Key", hasKey, vm)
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
        ToggleRow("隐藏敏感对话记录", "开启后，新对话中识别到的敏感文字会在保存时隐藏。关闭时保留正文，可重开和复制。",
            state.preferences.maskSensitiveHistory) { vm.updatePreferences { prefs -> prefs.copy(maskSensitiveHistory = it) } }
        HorizontalDivider()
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
private fun PermissionSettings(state: UiState, vm: AndmoreViewModel, activity: MainActivity) {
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
    SectionBox {
        Text("管理所有文件", style = MaterialTheme.typography.titleMedium)
        StatusText(if (state.sharedFilesAllowed) "已授权" else "未授权")
        Text("允许 Andmore 按你的请求直接读取、保存和整理共享存储里的文件。读取的文本可能交给当前模型处理。")
        OutlinedButton(onClick = activity::manageSharedFiles) {
            Text(if (state.sharedFilesAllowed) "管理文件权限" else "授权管理所有文件")
        }
        Text("单次文本读取上限", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            textReadOptionsMiB.forEach { limit ->
                FilterChip(selected = textReadMiB(state.preferences.fileReadMiB) == limit,
                    onClick = { vm.updatePreferences { it.copy(fileReadMiB = limit) } },
                    label = { Text("$limit MiB") })
            }
        }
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
internal fun SectionBox(content: @Composable ColumnScope.() -> Unit) {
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
