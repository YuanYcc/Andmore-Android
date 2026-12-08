package ai.andmore.ui

import ai.andmore.*
import ai.andmore.auth.CHATGPT_PROFILE
import ai.andmore.agent.identityKey
import ai.andmore.agent.Kind
import ai.andmore.agent.ResultCard
import ai.andmore.agent.ReasoningEffort
import ai.andmore.agent.serviceAttempt
import ai.andmore.agent.serviceMessage
import ai.andmore.bridge.exchangeLimit
import ai.andmore.bridge.parseExchange
import ai.andmore.bridge.toExchange
import ai.andmore.device.AppLinks
import ai.andmore.device.ProjectionState
import ai.andmore.store.Turn
import ai.andmore.store.ToolReceipt
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.StopScreenShare
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val big: RoundedCornerShape
    @Composable @ReadOnlyComposable get() = andmoreTokens.radius(5)
private val medium: RoundedCornerShape
    @Composable @ReadOnlyComposable get() = andmoreTokens.radius()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AndmoreApp(vm: AndmoreViewModel, activity: MainActivity) {
    val state by vm.state.collectAsStateWithLifecycle()
    val projection by vm.projection.collectAsStateWithLifecycle()
    val workspace by vm.workspaceTarget.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var settings by rememberSaveable { mutableStateOf<String?>(null) }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var mapCard by remember { mutableStateOf<ResultCard?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    val localView = LocalView.current
    val systemDark = isSystemInDarkTheme()
    val appearanceStore = remember(activity) { AppearanceStore(activity) }
    var appearance by remember(appearanceStore) { mutableStateOf(appearanceStore.read()) }
    val legacyMode = AppearanceMode.fromLegacy(state.preferences.theme)
    val night = (appearance.mode ?: legacyMode).isDark(systemDark)
    val wallpaper = appearanceStore.wallpaperFile(appearance.wallpaper)
    var loadingWallpaper by remember { mutableStateOf(false) }
    val pickWallpaper = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !loadingWallpaper) scope.launch {
            loadingWallpaper = true
            try {
                serviceAttempt { withContext(Dispatchers.IO) { appearanceStore.importWallpaper(uri) } }
                    .onSuccess { name ->
                        val previous = appearance.wallpaper
                        appearance = appearance.copy(wallpaper = name)
                        appearanceStore.write(appearance)
                        withContext(Dispatchers.IO) { appearanceStore.deleteWallpaper(previous) }
                        vm.notice("已更新本地背景")
                    }
                    .onFailure { vm.notice(serviceMessage(it)) }
            } finally {
                loadingWallpaper = false
            }
        }
    }
    fun resetWallpaper(reset: Boolean) {
        val previous = appearance.wallpaper
        appearance = if (reset) Appearance(mode = AppearanceMode.SYSTEM) else appearance.copy(wallpaper = null)
        appearanceStore.write(appearance)
        scope.launch(Dispatchers.IO) { appearanceStore.deleteWallpaper(previous) }
    }
    val openLink = remember(activity) { { url: String -> activity.openFromUser(url) } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), vm::attach)
    val pickDocuments = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), vm::attachDocuments)
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    val importChat = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            serviceAttempt { withContext(Dispatchers.IO) {
                val bytes = activity.contentResolver.openInputStream(uri)?.use { it.readNBytes(exchangeLimit + 1) }
                    ?: throw ai.andmore.agent.ServiceError("无法打开对话文件")
                if (bytes.size > exchangeLimit) throw ai.andmore.agent.ServiceError("对话文件超过 2 MB")
                parseExchange(bytes.toString(Charsets.UTF_8))
            } }.onSuccess { vm.importConversation(it); sheet = null; draft = "" }
                .onFailure { vm.notice(serviceMessage(it)) }
        }
    }
    val exportChat = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val chat = state.history.firstOrNull { it.id == exportId }
        exportId = null
        if (uri != null && chat != null) scope.launch {
            serviceAttempt { withContext(Dispatchers.IO) {
                val output = chat.toExchange().toByteArray(Charsets.UTF_8)
                activity.contentResolver.openOutputStream(uri)?.use { it.write(output) }
                    ?: throw ai.andmore.agent.ServiceError("无法写入对话文件")
            } }.onSuccess { vm.notice("对话已导出") }.onFailure { vm.notice(serviceMessage(it)) }
        }
    }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(state.notice) {
        state.notice?.let {
            snack.showSnackbar(it, duration = SnackbarDuration.Short)
            if (vm.state.value.notice == it) vm.notice(null)
        }
    }
    SideEffect {
        WindowCompat.getInsetsController(activity.window, localView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
    }
    androidx.activity.compose.BackHandler(settings != null && workspace == null) { settings = null }
    AndmoreTheme(appearance, night) {
        val tokens = andmoreTokens
        val page = when {
            !state.loaded -> "loading"
            workspace != null -> "workspace"
            settings != null -> "settings/$settings"
            else -> "chat"
        }
        val pageFade = remember { Animatable(1f) }
        LaunchedEffect(page) {
            val duration = tokens.time(190)
            if (duration > 0) {
                pageFade.snapTo(.88f)
                pageFade.animateTo(1f, tween(duration))
            } else pageFade.snapTo(1f)
        }
        AndmoreBackdrop(wallpaper, Modifier.fillMaxSize()) {
            Scaffold(containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground,
                contentWindowInsets = WindowInsets.safeDrawing.exclude(WindowInsets.ime),
                snackbarHost = { SnackbarHost(snack) }) { inset ->
                Box(Modifier.fillMaxSize().padding(inset).imePadding().graphicsLayer {
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                    alpha = pageFade.value
                }) {
                    val section = settings
                    if (!state.loaded) {
                        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(tokens.space(12))) {
                            PrismMark(Modifier.size(34.dp))
                            Text("正在打开 Andmore", style = MaterialTheme.typography.labelMedium)
                            LinearProgressIndicator(Modifier.width(112.dp))
                        }
                    }
                    else if (workspace != null) key(workspace) {
                        Box(Modifier.align(Alignment.TopCenter)) {
                            WorkspaceScreen(checkNotNull(workspace), activity) { vm.openWorkspace(null) }
                        }
                    }
                    else if (section != null) {
                        SettingsScreen(section, state, vm, activity, { settings = it }, { settings = null }) {
                            AppearanceScreen(appearance, legacyMode, wallpaper, { value, persist ->
                                if (loadingWallpaper) appearance = value.sanitized().copy(wallpaper = appearance.wallpaper)
                                else appearance = value.sanitized()
                                if (persist) appearanceStore.write(appearance)
                            }, {
                                if (!loadingWallpaper) pickWallpaper.launch(arrayOf("image/*"))
                            }, { if (!loadingWallpaper) resetWallpaper(false) }, { if (!loadingWallpaper) resetWallpaper(true) })
                        }
                    } else {
                        Column(Modifier.widthIn(max = 850.dp).fillMaxSize().align(Alignment.TopCenter)) {
                            ChatTop(state, { sheet = "history" }, { vm.newChat(); draft = "" },
                                { sheet = "models" }, { settings = "models" }, { settings = "control" }, { vm.openWorkspace() },
                                { settings = "devices" })
                            if (projection.active || state.screenAnswer.isNotBlank() || state.screenError != null)
                                ScreenStatus(state, projection, { sheet = "screen" }, { vm.stopScreen(activity) })
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                if (state.conversation.turns.isEmpty()) {
                                    Welcome(
                                        ready = state.modelReady,
                                        starter = { draft = it },
                                        configure = {
                                            if (state.profile.id == CHATGPT_PROFILE) {
                                                val api = state.preferences.profiles.firstOrNull(state::profileReady)
                                                    ?: state.preferences.profiles.first()
                                                vm.updatePreferences { it.copy(active = api.id) }
                                            }
                                            settings = "models"
                                        },
                                        chatGpt = {
                                            if (state.chatGptAccount == null) activity.connectChatGpt()
                                            else {
                                                vm.updatePreferences { it.copy(active = CHATGPT_PROFILE) }
                                                settings = "models"
                                            }
                                        },
                                        signingIn = state.chatGptSigningIn,
                                        chatGptBusy = state.chatGptBusy,
                                        cancelSignIn = vm::cancelChatGptSignIn,
                                        devices = { settings = "devices" }
                                    )
                                } else ConversationPane(state, openLink, vm::dismissError, vm::notice) { card ->
                                    val target = card.localTarget
                                    if (target == null) mapCard = card
                                    else scope.launch {
                                        serviceAttempt { activity.showLocalTarget(target) }.onFailure { vm.notice(serviceMessage(it)) }
                                    }
                                }
                            }
                            Composer(draft, { draft = it }, state, projection, {
                                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }, { vm.attach(null) }, { pickDocuments.launch(arrayOf("*/*")) }, vm::detachDocument,
                                { sheet = "screen" }, vm::toggleTemporary, { sheet = "models" }, vm::setReasoning, {
                                if (!state.modelReady) settings = "models"
                                else if (vm.send(draft, activity)) draft = ""
                            }, vm::stopReply)
                        }
                    }
                }
            }
        }
        when (sheet) {
            "history" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
                HistorySheet(state, vm, { sheet = "automation_history" }, { sheet = null; settings = "devices" },
                    { importChat.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) },
                    { id -> exportId = id; exportChat.launch("Andmore-对话.json") }) { sheet = null; draft = "" }
            }
            "automation_history" -> AutomationConversationSheet(vm) { sheet = null }
            "models" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
                Column(Modifier.fillMaxWidth().heightIn(max = 500.dp).verticalScroll(rememberScrollState())
                    .padding(start = 22.dp, end = 22.dp, bottom = 25.dp)) {
                    Text("切换模型", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(9.dp))
                    state.modelProfiles.forEach { profile ->
                        ListItem(
                            headlineContent = { Text(profile.name) },
                            supportingContent = {
                                val display = if (profile.id == CHATGPT_PROFILE) state.chatGptModelName else profile.model
                                Text(display.ifBlank { "未设置模型" })
                            },
                            leadingContent = { RadioButton(state.profile.id == profile.id, onClick = null) },
                            trailingContent = { Text(if (state.profileReady(profile)) "已配置" else "未配置",
                                style = MaterialTheme.typography.labelMedium) },
                            modifier = Modifier.clickable {
                                vm.updatePreferences { it.copy(active = profile.id) }
                                    if (profile.id != CHATGPT_PROFILE) sheet = null
                                    else if (state.chatGptAccount?.planAllowed == true) {
                                        if (state.chatGptModels.isEmpty()) vm.reloadChatGptModels()
                                    } else { sheet = null; settings = "models" }
                            }
                        )
                    }
                    if (state.profile.id == CHATGPT_PROFILE && state.chatGptAccount?.planAllowed == true) {
                        Text("ChatGPT 模型", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                        state.chatGptModels.forEach { choice ->
                            ListItem(headlineContent = { Text(choice.label) },
                                leadingContent = { RadioButton(state.profile.model == choice.id, onClick = null) },
                                modifier = Modifier.clickable { vm.selectChatGptModel(choice.id); sheet = null })
                        }
                        if (state.chatGptModels.isEmpty()) TextButton(onClick = vm::reloadChatGptModels) { Text("刷新模型") }
                    }
                    TextButton(onClick = { sheet = null; settings = "models" }) { Text("打开模型设置") }
                }
            }
            "screen" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
                ScreenSheet(state, projection, activity, { continuous, question ->
                    sheet = null
                    if (!state.modelReady) settings = "models" else vm.analyzeScreen(activity, continuous, question)
                }, { vm.stopScreen(activity) })
            }
        }
        mapCard?.let { card ->
            ModalBottomSheet(onDismissRequest = { mapCard = null }) {
                MapSheet(card, vm, openLink)
            }
        }
        state.link?.let { request ->
            AlertDialog(onDismissRequest = { request.answer(false) },
                title = { Text(if (request.localEdit) request.title else "打开 ${request.title}") },
                text = {
                    if (request.localEdit) Text(request.url, modifier = Modifier.heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                    else Text(request.url)
                },
                confirmButton = { Button(onClick = { request.answer(true) }) { Text(if (request.localEdit) "应用修改" else "打开") } },
                dismissButton = { TextButton(onClick = { request.answer(false) }) { Text("取消") } })
        }
        state.phonePrompt?.let { request -> key(request) { ChatPhoneConsent(request) } }
    }
}

@Composable
private fun ChatPhoneConsent(request: PhoneControlConfirmation) {
    var allowSend by remember { mutableStateOf(false) }
    var allowVision by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { request.answer(null) },
        title = { Text("操作 ${request.app}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(request.pkg, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                Text(request.goal)
                Text("执行模型 ${request.model}", style = MaterialTheme.typography.labelMedium)
                Text("保持手机解锁。该 App 当前页面的可见控件会交给模型。可以从通知栏随时停止。",
                    style = MaterialTheme.typography.bodySmall)
                PanelToggle("授权发送消息或提交内容", allowSend) { allowSend = it }
                if (Build.VERSION.SDK_INT >= 34) {
                    PanelToggle("授权必要时分析窗口截图", allowVision) { allowVision = it }
                }
            }
        },
        confirmButton = { Button(onClick = { request.answer(PhoneConsent(allowSend, allowVision)) }) { Text("确认执行") } },
        dismissButton = { TextButton(onClick = { request.answer(null) }) { Text("取消") } })
}

@Composable
private fun ChatTop(state: UiState, history: () -> Unit, new: () -> Unit, models: () -> Unit, settings: () -> Unit,
                    control: () -> Unit, workspace: () -> Unit, devices: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = andmoreTokens.space(9)), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = history) { Icon(Icons.Outlined.Menu, "对话历史") }
        Row(Modifier.weight(1f).clip(medium).clickable(onClick = models).padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f, fill = false)) {
                Text("Andmore AI", style = MaterialTheme.typography.titleMedium, maxLines = 1)
                val display = if (state.profile.id == CHATGPT_PROFILE) state.chatGptModelName else state.profile.model
                Text(display.ifBlank { state.profile.name }.let { if (state.modelReady) it else "${state.profile.name} · 未配置" },
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Outlined.ExpandMore, "切换模型", Modifier.size(18.dp).padding(start = 2.dp))
        }
        IconButton(onClick = new) { Icon(Icons.Outlined.EditNote, "新建对话") }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "更多功能") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("设备连接") }, leadingIcon = { Icon(Icons.Outlined.Devices, null) },
                    onClick = { menu = false; devices() })
                DropdownMenuItem(text = { Text("文件与应用") }, leadingIcon = { Icon(Icons.Outlined.FolderOpen, null) },
                    onClick = { menu = false; workspace() })
                DropdownMenuItem(text = { Text("手机控制") }, leadingIcon = { Icon(Icons.Outlined.TouchApp, null) },
                    onClick = { menu = false; control() })
                DropdownMenuItem(text = { Text("设置") }, leadingIcon = { Icon(Icons.Outlined.Settings, null) },
                    onClick = { menu = false; settings() })
            }
        }
    }
}

@Composable
private fun Welcome(
    ready: Boolean, starter: (String) -> Unit, configure: () -> Unit, chatGpt: () -> Unit,
    signingIn: Boolean, chatGptBusy: Boolean, cancelSignIn: () -> Unit, devices: () -> Unit
) {
    val c = MaterialTheme.colorScheme
    val t = andmoreTokens
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = t.space(22)),
        verticalArrangement = Arrangement.Center) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(t.space(9))) {
            PrismMark(Modifier.size(23.dp))
            Text("ANDMORE / 个人工作台", color = c.primary, style = MaterialTheme.typography.labelMedium)
        }
        Spacer(Modifier.height(t.space(8)))
        Text("想做点什么？", style = MaterialTheme.typography.displaySmall, color = c.onBackground)
        Text("查资料、找文件，或让 AI 看懂画面。", style = MaterialTheme.typography.bodyMedium,
            color = c.onSurfaceVariant)
        HorizontalDivider(Modifier.padding(top = t.space(14), bottom = t.space(4)), color = c.outlineVariant)
        if (!ready) {
            Spacer(Modifier.height(12.dp))
            if (signingIn) {
                Text("在浏览器完成 ChatGPT 授权后返回此应用。", style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = cancelSignIn) { Text("取消登录") }
            } else FilledTonalButton(onClick = chatGpt, enabled = !chatGptBusy,
                modifier = Modifier.fillMaxWidth()) { Text("Continue with ChatGPT") }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().clip(medium).clickable(onClick = configure)
                .background(glassFill()).border(glassEdge(), medium).padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Key, null, Modifier.size(19.dp), tint = c.primary)
                Spacer(Modifier.width(10.dp))
                Text("使用 API Key", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(17.dp))
            }
        }
        Spacer(Modifier.height(19.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Starter("附近餐厅", Icons.Outlined.Place, c.primaryContainer, c.onPrimaryContainer, Modifier.weight(1f)) {
                starter("帮我找步行范围内还在营业的餐厅，优先评分较高的。")
            }
            Starter("Steam 新作", Icons.Outlined.SportsEsports, c.secondaryContainer, c.onSecondaryContainer, Modifier.weight(1f)) {
                starter("帮我找几款 Steam 最近发售的休闲游戏，有港区价格的话也列出来。")
            }
        }
        Spacer(Modifier.height(9.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Starter("正在直播", Icons.Outlined.LiveTv, c.tertiaryContainer, c.onTertiaryContainer, Modifier.weight(1f)) {
                starter("帮我看看有没有 GTA 6 主播正在直播，标明平台和实时来源。")
            }
            Starter("设备连接", Icons.Outlined.Devices, c.secondaryContainer, c.onSecondaryContainer, Modifier.weight(1f), devices)
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun Starter(title: String, icon: ImageVector, accent: Color, onAccent: Color, modifier: Modifier, click: () -> Unit) {
    Surface(onClick = click, modifier = modifier.heightIn(min = 58.dp), shape = medium,
        color = glassFill(), border = glassEdge()) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(29.dp).clip(andmoreTokens.radius(-9)).background(accent), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(17.dp), tint = onAccent)
            }
            Text(title, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Composer(draft: String, change: (String) -> Unit, state: UiState, projection: ProjectionState,
                     pick: () -> Unit, detach: () -> Unit, pickDocuments: () -> Unit, detachDocument: (ChatDocument) -> Unit,
                     screen: () -> Unit, privacy: () -> Unit,
                     models: () -> Unit, selectReasoning: (ReasoningEffort) -> Unit,
                     send: () -> Unit, stop: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val photo = state.attachment
    var choosingReasoning by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth().padding(start = 15.dp, end = 15.dp, top = 4.dp, bottom = 9.dp),
        shape = big, color = glassFill(), border = glassEdge()) {
        Column(Modifier.padding(horizontal = andmoreTokens.space(13), vertical = andmoreTokens.space(8))) {
            if (photo != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val bytes = remember(photo) { Base64.decode(photo.base64, Base64.DEFAULT) }
                    AsyncImage(bytes, "已选图片", Modifier.size(48.dp).clip(medium), contentScale = ContentScale.Crop)
                    Text("已选图片", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium)
                    IconButton(onClick = detach) { Icon(Icons.Outlined.Close, "移除图片") }
                }
            }
            if (state.loadingDocuments) Text("正在读取附件", style = MaterialTheme.typography.labelMedium)
            state.documents.forEach { document ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.InsertDriveFile, null, Modifier.size(16.dp))
                    Text(document.name, Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                    IconButton(onClick = { detachDocument(document) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Outlined.Close, "移除 ${document.name}", Modifier.size(16.dp))
                    }
                }
            }
            BasicTextField(value = draft, onValueChange = change, maxLines = 5,
                modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
                    .heightIn(min = 31.dp).semantics { contentDescription = "消息输入" },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface), cursorBrush = SolidColor(c.primary),
                decorationBox = { inner ->
                    Box {
                        if (draft.isBlank()) Text(if (state.busy) "补充引导…" else "问点什么…", style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
                        inner()
                    }
                })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = pick, modifier = Modifier.size(38.dp)) { Icon(Icons.Outlined.AddPhotoAlternate, "添加图片") }
                var more by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { more = true }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Outlined.Add, "附件和更多操作")
                    }
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                        DropdownMenuItem(text = { Text("选择文本或代码文件") },
                            onClick = { more = false; pickDocuments() })
                        DropdownMenuItem(text = { Text("屏幕共享") },
                            leadingIcon = { Icon(if (projection.active) Icons.AutoMirrored.Outlined.StopScreenShare else
                                Icons.Outlined.ScreenshotMonitor, null) },
                            onClick = { more = false; screen() })
                        DropdownMenuItem(text = { Text(if (state.privateMode) "关闭临时对话" else "开启临时对话") },
                            enabled = !state.busy, onClick = { more = false; privacy() })
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    TextButton(onClick = models, enabled = !state.busy, contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text(state.profile.model.ifBlank { state.profile.name }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (state.reasoningChoices.size > 1) Box {
                    TextButton(onClick = { choosingReasoning = true }, enabled = !state.busy,
                        contentPadding = PaddingValues(horizontal = 5.dp)) {
                        Text("思考·${state.reasoning.label}", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                    DropdownMenu(expanded = choosingReasoning, onDismissRequest = { choosingReasoning = false }) {
                        state.reasoningChoices.forEach { effort ->
                            DropdownMenuItem(text = { Text(if (effort == ReasoningEffort.DEFAULT) "服务默认" else effort.label) },
                                leadingIcon = { RadioButton(effort == state.reasoning, onClick = null) },
                                onClick = { selectReasoning(effort); choosingReasoning = false })
                        }
                    }
                }
                if (state.busy) IconButton(onClick = stop, modifier = Modifier.size(38.dp)) {
                    Icon(Icons.Outlined.Stop, "停止回复")
                }
                FilledIconButton(onClick = send, modifier = Modifier.size(43.dp),
                    enabled = !state.loadingDocuments && (draft.isNotBlank() || photo != null || state.documents.isNotEmpty())) {
                    Icon(Icons.Outlined.ArrowUpward, if (state.busy) "发送引导" else "发送")
                }
            }
        }
    }
}

@Composable
private fun ScreenStatus(state: UiState, projection: ProjectionState, open: () -> Unit, stop: () -> Unit) {
    val active = projection.active
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(medium)
        .background(MaterialTheme.colorScheme.primaryContainer).clickable(onClick = open)
        .padding(start = 13.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.ScreenshotMonitor, null, Modifier.size(18.dp))
        Text(when {
            active -> "屏幕共享中"
            state.screenError != null -> "屏幕分析需要处理"
            else -> "查看屏幕分析"
        }, Modifier.weight(1f).padding(8.dp), style = MaterialTheme.typography.labelMedium)
        IconButton(onClick = if (active) stop else open) {
            Icon(if (active) Icons.Outlined.Stop else Icons.AutoMirrored.Outlined.ArrowForward, if (active) "停止共享" else "查看分析")
        }
    }
}

@Composable
private fun ScreenSheet(state: UiState, projection: ProjectionState, activity: MainActivity,
                        start: (Boolean, String) -> Unit, stop: () -> Unit) {
    var question by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(horizontal = 23.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("屏幕分析", style = MaterialTheme.typography.titleLarge)
        Text("系统会请求授权。选中的画面会发送到当前视觉模型。截图只保留在应用内存中。",
            style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(question, { question = it }, label = { Text("想检查什么？") },
            modifier = Modifier.fillMaxWidth(), maxLines = 3)
        if (projection.active) Button(onClick = stop) { Text("停止屏幕共享") }
        else {
            Button(onClick = { start(false, question) }) { Text("授权并截取一次") }
            Text("授权后有 5 秒可切换页面。连续模式在你使用其他应用时约每 15 秒分析一次新画面。",
                style = MaterialTheme.typography.bodyMedium)
            if (!state.notificationsAllowed)
                OutlinedButton(onClick = activity::allowNotifications) { Text("允许连续共享通知") }
            OutlinedButton(onClick = { start(true, question) }, enabled = state.notificationsAllowed) {
                Text("授权并开始连续分析")
            }
        }
        state.screenError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (state.screenAnswer.isNotBlank()) Markdown(state.screenAnswer, activity::openFromUser)
    }
}

@Composable
private fun ConversationPane(state: UiState, open: (String) -> Unit, dismiss: () -> Unit,
                             notice: (String?) -> Unit, preview: (ResultCard) -> Unit) {
    key(state.conversation.id) {
        val position = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val latestRequest = state.conversation.turns.lastOrNull { it.role == "user" }?.id
        // 反向列表用稳定的底部锚点。只有发送和点击按钮才主动滚动。
        LaunchedEffect(latestRequest) { position.scrollToItem(0) }
        Box(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), state = position, reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(andmoreTokens.space(15), Alignment.Bottom),
                contentPadding = PaddingValues(horizontal = 17.dp, vertical = 12.dp)) {
                item("bottom") { Spacer(Modifier.height(4.dp)) }
                if (state.error != null) item("error") {
                    Row(Modifier.fillMaxWidth().clip(medium).background(MaterialTheme.colorScheme.errorContainer)
                        .padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(state.error, Modifier.weight(1f).padding(vertical = 9.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                        IconButton(onClick = dismiss) { Icon(Icons.Outlined.Close, "关闭提示") }
                    }
                }
                if (state.busy && state.replyId != null) item(state.replyId) {
                    TurnBubble(Turn(id = state.replyId, role = "assistant", text = state.streaming, cards = state.cards,
                        toolReceipts = state.runningTools.map { ToolReceipt(it.label, it.status, it.error, it.files) }),
                        open, preview, notice, streaming = true)
                }
                items(state.conversation.turns.asReversed(), key = { it.id }) { turn ->
                    TurnBubble(turn, open, preview, notice)
                }
            }
            if (position.canScrollBackward) SmallFloatingActionButton(
                onClick = { scope.launch { position.scrollToItem(0) } },
                modifier = Modifier.align(Alignment.BottomCenter).padding(9.dp)
            ) { Icon(Icons.Outlined.KeyboardArrowDown, "回到底部") }
        }
    }
}

@Composable
private fun TurnBubble(turn: Turn, open: (String) -> Unit, preview: (ResultCard) -> Unit,
                       notice: (String?) -> Unit, streaming: Boolean = false) {
    val c = MaterialTheme.colorScheme
    if (turn.role == "user") {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Surface(Modifier.widthIn(max = 590.dp).fillMaxWidth(.88f), shape = medium,
                color = c.secondaryContainer, contentColor = c.onSecondaryContainer) {
                Column(Modifier.padding(horizontal = 15.dp, vertical = 9.dp)) {
                    SelectionContainer { Text(turn.text, style = MaterialTheme.typography.bodyLarge) }
                    if (turn.attachmentNames.isNotEmpty()) Text(turn.attachmentNames.joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium)
                    CopyTextButton(turn.text, "复制消息", notice)
                }
            }
        }
    } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val unique = remember(turn.cards) { turn.cards.distinctBy(ResultCard::identityKey) }
        val files = unique.filter { it.kind == Kind.FILE }
        if (turn.toolReceipts.isNotEmpty() || files.isNotEmpty() || streaming && turn.text.isBlank())
            ToolSummary(turn.toolReceipts, files, streaming, preview)
        if (turn.text.isNotBlank()) AssistantRow { Markdown(turn.text, open) }
        val cards = unique.filterNot { it.kind == Kind.FILE }
        if (cards.isNotEmpty()) Cards(cards, open, preview)
        if (!streaming && turn.text.isNotBlank()) CopyTextButton(turn.text, "复制全文", notice)
        if (turn.stopped) Text("已停止", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        turn.usage?.let { Text(it.label(), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant) }
        turn.errorId?.let { id ->
            val context = LocalContext.current
            TextButton(onClick = {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Error ID", id))
            }) { Text("复制 Error ID $id") }
        }
        turn.failure?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun CopyTextButton(text: String, label: String, notice: (String?) -> Unit) {
    val context = LocalContext.current
    TextButton(onClick = {
        runCatching {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Andmore AI", text))
        }.onSuccess { notice("已复制到剪贴板") }.onFailure { notice("复制失败，请重试") }
    }, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Icon(Icons.Outlined.ContentCopy, null, Modifier.size(15.dp))
        Text(label, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun AssistantRow(content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(29.dp).clip(andmoreTokens.radius(-8)).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center) {
            PrismMark(Modifier.size(17.dp).semantics { contentDescription = "Andmore AI" })
        }
        Box(Modifier.weight(1f).padding(start = 10.dp, top = 2.dp)) { content() }
    }
}

@Composable
private fun ToolSummary(values: List<ToolReceipt>, cards: List<ResultCard>, busy: Boolean, preview: (ResultCard) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val fileCount = (values.flatMap { it.files } + cards.map { it.localTarget?.resource ?: it.title }).distinct().size
    val errors = values.count { it.status == "error" }
    val c = MaterialTheme.colorScheme
    Surface(Modifier.widthIn(max = 380.dp).fillMaxWidth(), color = glassFill(),
        shape = andmoreTokens.radius(-6), border = glassEdge()) {
        Column {
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 11.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (busy) CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp)
                else Icon(Icons.Outlined.Checklist, null, Modifier.size(16.dp), tint = c.primary)
                val text = if (values.isEmpty() && cards.isEmpty()) "正在连接模型"
                    else listOfNotNull(if (busy) "正在使用工具" else "工具与文件", "${values.size} 项工具".takeIf { values.isNotEmpty() },
                        "$fileCount 个文件".takeIf { fileCount > 0 }, "$errors 项失败".takeIf { errors > 0 }).joinToString(" · ")
                Text(text, Modifier.weight(1f).padding(start = 7.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium)
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, "工具与文件详情", Modifier.size(17.dp))
            }
            AnimatedVisibility(expanded, enter = andmoreTokens.enter(), exit = andmoreTokens.exit()) {
                Column(Modifier.heightIn(max = 218.dp).verticalScroll(rememberScrollState()).padding(horizontal = 11.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    values.forEach { item ->
                        val status = when (item.status) { "error" -> "失败"; "done" -> "完成"; "stopped" -> "已停止"; else -> "进行中" }
                        Text("${item.label} · $status", style = MaterialTheme.typography.labelMedium,
                            color = if (item.status == "error") c.error else c.onSurface)
                        item.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.error) }
                        item.files.forEach { file ->
                            Text(file, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                    cards.forEach { card ->
                        Row(Modifier.fillMaxWidth().clip(andmoreTokens.radius(-11)).clickable { preview(card) }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.FolderOpen, null, Modifier.size(15.dp), tint = c.primary)
                            Text(card.title, Modifier.weight(1f).padding(horizontal = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium, color = c.primary)
                            Icon(Icons.AutoMirrored.Outlined.OpenInNew, "定位文件", Modifier.size(13.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Cards(cards: List<ResultCard>, open: (String) -> Unit, preview: (ResultCard) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Surface(Modifier.widthIn(max = 460.dp).fillMaxWidth(), shape = andmoreTokens.radius(-6),
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Link, null, Modifier.size(16.dp))
                Text("${cards.size} 条工具来源", Modifier.weight(1f).padding(start = 8.dp),
                    style = MaterialTheme.typography.labelMedium)
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    if (expanded) "收起来源" else "展开来源", Modifier.size(18.dp))
            }
            if (expanded) Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                cards.forEach { card -> ResultTile(card, open) { preview(card) } }
            }
        }
    }
}

private fun cardIcon(kind: Kind) = when (kind) {
    Kind.GAME -> Icons.Outlined.SportsEsports
    Kind.VIDEO -> Icons.Outlined.PlayCircleOutline
    Kind.LIVE -> Icons.Outlined.LiveTv
    Kind.MAP, Kind.PLACE -> Icons.Outlined.Place
    Kind.PRODUCT -> Icons.Outlined.ShoppingBag
    Kind.EMAIL -> Icons.Outlined.Email
    Kind.WEB -> Icons.Outlined.TravelExplore
    Kind.LINK -> Icons.AutoMirrored.Outlined.OpenInNew
    Kind.FILE -> Icons.Outlined.InsertDriveFile
    Kind.APP -> Icons.Outlined.Apps
}

@Composable
private fun ResultTile(card: ResultCard, open: (String) -> Unit, map: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val showImage = card.image?.takeIf(AppLinks::validHttps)
    Surface(shape = medium, border = glassEdge(), color = glassFill(),
        onClick = { if (card.localTarget != null) map() else open(card.url) },
        enabled = card.localTarget != null || AppLinks.validHttps(card.url)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(11.dp), verticalAlignment = Alignment.Top) {
                if (showImage == null) {
                    Box(Modifier.size(42.dp).clip(andmoreTokens.radius(-6)).background(c.primaryContainer),
                        contentAlignment = Alignment.Center) { Icon(cardIcon(card.kind), null, tint = c.onPrimaryContainer, modifier = Modifier.size(21.dp)) }
                } else {
                    AsyncImage(showImage, null, Modifier.size(82.dp, 53.dp).clip(andmoreTokens.radius(-8)).background(c.surfaceVariant),
                        contentScale = ContentScale.Crop)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text("${card.kind.label} · ${card.source}", style = MaterialTheme.typography.labelMedium, color = c.primary)
                    Text(card.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (card.subtitle.isNotBlank())
                        Text(card.subtitle, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                }
                Icon(Icons.AutoMirrored.Outlined.OpenInNew, if (card.localTarget == null) "打开来源" else "查看本机位置",
                    Modifier.size(17.dp), tint = c.onSurfaceVariant)
            }
            if (card.detail.isNotBlank()) Text(card.detail, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            val meta = listOfNotNull(card.price, card.rating?.let { "★ $it" }).joinToString("   ")
            if (meta.isNotBlank()) Text(meta, color = c.primary, style = MaterialTheme.typography.labelMedium)
            val hasPoint = card.latitude != null && card.longitude != null
            if (hasPoint || card.navigation != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (hasPoint) TextButton(onClick = map) { Text("查看地图") }
                    card.navigation?.let { TextButton(onClick = { open(it) }) { Text("导航") } }
                }
            }
        }
    }
}

@Composable
private fun HistorySheet(state: UiState, vm: AndmoreViewModel, openAutomation: () -> Unit, openDevices: () -> Unit,
                         importChat: () -> Unit, exportChat: (String) -> Unit, dismiss: () -> Unit) {
    var filter by rememberSaveable { mutableStateOf("") }
    var delete by remember { mutableStateOf<String?>(null) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(horizontal = 17.dp).heightIn(max = 560.dp).padding(bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("对话历史", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { vm.newChat(); dismiss() }) { Text("新建对话") }
        }
        PanelLink("自动任务对话", "查看重要消息处理记录", onClick = openAutomation)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = openDevices) { Text("跨设备任务") }
            TextButton(onClick = importChat, enabled = !state.busy) { Text("导入对话") }
        }
        OutlinedTextField(filter, { filter = it }, label = { Text("搜索对话") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), leadingIcon = { Icon(Icons.Outlined.Search, null) })
        Spacer(Modifier.height(8.dp))
        val entries = state.history.filter { e -> filter.isBlank() || e.title.contains(filter, true) || e.turns.any { it.text.contains(filter, true) } }
        if (entries.isEmpty()) Text(if (filter.isBlank()) "还没有保存的对话" else "没有匹配的对话",
            Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn {
            items(entries, key = { it.id }) { saved ->
                var menu by remember { mutableStateOf(false) }
                val date = remember(saved.updated) {
                    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                        .format(java.util.Date(saved.updated))
                }
                ListItem(headlineContent = { Text(saved.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(date) },
                    leadingContent = { Icon(Icons.Outlined.ChatBubbleOutline, null) },
                    trailingContent = {
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreHoriz, "对话选项") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("重命名") }, onClick = { menu = false; name = saved.savedTitle; renaming = saved.id })
                                DropdownMenuItem(text = { Text("导出 JSON") }, onClick = { menu = false; exportChat(saved.id) })
                                DropdownMenuItem(text = { Text("删除") }, onClick = { menu = false; delete = saved.id })
                            }
                        }
                    },
                    modifier = Modifier.clickable { vm.select(saved); dismiss() })
            }
        }
    }
    renaming?.let { id ->
        AlertDialog(onDismissRequest = { renaming = null }, title = { Text("重命名对话") },
            text = {
                OutlinedTextField(name, { name = it.take(60) }, singleLine = true, label = { Text("标题") },
                    modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = { vm.renameHistory(id, name); renaming = null }) {
                    Text("保存")
                }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("取消") } })
    }
    delete?.let { id ->
        AlertDialog(onDismissRequest = { delete = null }, title = { Text("删除这段对话？") },
            confirmButton = { TextButton(onClick = { vm.deleteHistory(id); delete = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { delete = null }) { Text("取消") } })
    }
}


@Composable
private fun MapSheet(card: ResultCard, vm: AndmoreViewModel, open: (String) -> Unit) {
    var zoom by remember(card) { mutableIntStateOf(15) }
    var image by remember(card) { mutableStateOf<ByteArray?>(null) }
    var error by remember(card) { mutableStateOf<String?>(null) }
    var loading by remember(card) { mutableStateOf(false) }
    LaunchedEffect(card, zoom) {
        loading = true
        error = null
        serviceAttempt { vm.mapImage(card, zoom) }.onSuccess { image = it }
            .onFailure { image = null; error = serviceMessage(it) }
        loading = false
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(card.title, style = MaterialTheme.typography.titleLarge)
        Text(card.source, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Box(Modifier.fillMaxWidth().aspectRatio(1.6f).clip(medium).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center) {
            val data = image
            if (data != null) AsyncImage(data, "地图预览", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            if (loading) CircularProgressIndicator()
            else error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconButton(onClick = { zoom-- }, enabled = zoom > 9) { Icon(Icons.Outlined.Remove, "缩小地图") }
            IconButton(onClick = { zoom++ }, enabled = zoom < 18) { Icon(Icons.Outlined.Add, "放大地图") }
            Spacer(Modifier.weight(1f))
            val target = vm.preview(card) ?: card.url
            TextButton(onClick = { open(target) }) { Text("在地图应用打开") }
        }
    }
}
