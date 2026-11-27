package ai.andmore.ui

import ai.andmore.*
import ai.andmore.auth.CHATGPT_PROFILE
import ai.andmore.automation.AutomationReport
import ai.andmore.agent.Kind
import ai.andmore.agent.ResultCard
import ai.andmore.agent.serviceAttempt
import ai.andmore.agent.serviceMessage
import ai.andmore.device.AppLinks
import ai.andmore.device.ProjectionState
import ai.andmore.store.Turn
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage

private val big = RoundedCornerShape(26.dp)
private val medium = RoundedCornerShape(19.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AndmoreApp(vm: AndmoreViewModel, activity: MainActivity) {
    val state by vm.state.collectAsStateWithLifecycle()
    val automation by vm.automation.collectAsStateWithLifecycle()
    val latestAutomation = automation.reports.firstOrNull()?.takeIf { it.timestamp >= state.conversation.updated ||
        state.conversation.turns.isEmpty() }
    val projection by vm.projection.collectAsStateWithLifecycle()
    var settings by rememberSaveable { mutableStateOf<String?>(null) }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var mapCard by remember { mutableStateOf<ResultCard?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    val localView = LocalView.current
    val systemDark = isSystemInDarkTheme()
    val openLink = remember(activity) { { url: String -> activity.openFromUser(url) } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), vm::attach)
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(state.notice) {
        state.notice?.let {
            snack.showSnackbar(it, duration = SnackbarDuration.Short)
            if (vm.state.value.notice == it) vm.notice(null)
        }
    }
    SideEffect {
        val dark = state.preferences.theme == "深色" || state.preferences.theme != "浅色" && systemDark
        WindowCompat.getInsetsController(activity.window, localView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    androidx.activity.compose.BackHandler(settings != null) { settings = null }
    AndmoreTheme(state.preferences.theme) {
        Scaffold(containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing.exclude(WindowInsets.ime),
            snackbarHost = { SnackbarHost(snack) }) { inset ->
            Box(Modifier.fillMaxSize().padding(inset).imePadding()) {
                val section = settings
                if (!state.loaded) CircularProgressIndicator(Modifier.align(Alignment.Center))
                else if (section != null) {
                    SettingsScreen(section, state, vm, activity, { settings = it }, { settings = null })
                } else {
                    Column(Modifier.widthIn(max = 850.dp).fillMaxSize().align(Alignment.TopCenter)) {
                        ChatTop(state, { sheet = "history" }, { vm.newChat(); draft = "" },
                            { sheet = "models" }, { settings = "models" }, { settings = "control" })
                        if (projection.active || state.screenAnswer.isNotBlank() || state.screenError != null)
                            ScreenStatus(state, projection, { sheet = "screen" }, { vm.stopScreen(activity) })
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            if (state.conversation.turns.isEmpty() && latestAutomation == null) {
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
                                    cancelSignIn = vm::cancelChatGptSignIn
                                )
                            } else ConversationPane(state, openLink, vm::dismissError, latestAutomation) { mapCard = it }
                        }
                        Composer(draft, { draft = it }, state, projection, {
                            pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }, { vm.attach(null) }, { sheet = "screen" }, vm::toggleTemporary, {
                            if (!state.modelReady) settings = "models"
                            else {
                                vm.send(draft, activity)
                                draft = ""
                            }
                        }, vm::stopReply)
                    }
                }
            }
        }
        when (sheet) {
            "history" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
                HistorySheet(state, vm) { sheet = null; draft = "" }
            }
            "models" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
                Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, bottom = 25.dp)) {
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
                                sheet = null
                                if (profile.id == CHATGPT_PROFILE) settings = "models"
                            }
                        )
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
                title = { Text("打开 ${request.title}") },
                text = { Text(request.url) },
                confirmButton = { Button(onClick = { request.answer(true) }) { Text("打开") } },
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
                    control: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(66.dp).padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically) {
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
        IconButton(onClick = control) { Icon(Icons.Outlined.TouchApp, "手机控制") }
        IconButton(onClick = settings) { Icon(Icons.Outlined.Settings, "设置") }
    }
}

@Composable
private fun Welcome(
    ready: Boolean, starter: (String) -> Unit, configure: () -> Unit, chatGpt: () -> Unit,
    signingIn: Boolean, chatGptBusy: Boolean, cancelSignIn: () -> Unit
) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp),
        verticalArrangement = Arrangement.Center) {
        Box(Modifier.fillMaxWidth().clip(big).background(
            Brush.linearGradient(listOf(c.primaryContainer, c.secondaryContainer, c.surfaceContainer)))
        ) {
            Canvas(Modifier.matchParentSize()) {
                for (i in 0..8) {
                    for (j in 0..10) {
                        val center = Offset(size.width - (i + 1) * 13.dp.toPx(), (j + 1) * 13.dp.toPx())
                        drawCircle(c.primary.copy(alpha = (0.36f - i * 0.033f).coerceAtLeast(.05f)), 1.15.dp.toPx(), center)
                    }
                }
                drawCircle(c.primary.copy(alpha = .15f), size.height * .50f,
                    Offset(size.width * .94f, size.height * .18f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
                drawCircle(c.primary.copy(alpha = .15f), size.height * .63f,
                    Offset(size.width * .94f, size.height * .18f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            }
            Column(Modifier.padding(start = 23.dp, top = 23.dp, end = 18.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(c.primary), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.AutoAwesome, null, tint = c.onPrimary, modifier = Modifier.size(24.dp))
                }
                Text("今天想做点什么？", style = MaterialTheme.typography.displaySmall,
                    color = c.onPrimaryContainer)
                Text("查附近、找资讯，或让 AI 看懂你选的画面。", style = MaterialTheme.typography.bodyMedium,
                    color = c.onPrimaryContainer)
            }
        }
        if (!ready) {
            Spacer(Modifier.height(12.dp))
            if (signingIn) {
                Text("在浏览器完成 ChatGPT 授权后返回此应用。", style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = cancelSignIn) { Text("取消登录") }
            } else FilledTonalButton(onClick = chatGpt, enabled = !chatGptBusy,
                modifier = Modifier.fillMaxWidth()) { Text("Continue with ChatGPT") }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().clip(medium).clickable(onClick = configure)
                .background(c.surface).border(1.dp, c.outlineVariant, medium).padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Key, null, Modifier.size(19.dp), tint = c.primary)
                Spacer(Modifier.width(10.dp))
                Text("使用 API Key", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(17.dp))
            }
        }
        Spacer(Modifier.height(19.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Starter("附近还在营业的餐厅", Icons.Outlined.Place, Modifier.weight(1f)) {
                starter("帮我找步行范围内还在营业的餐厅，优先评分较高的。")
            }
            Starter("Steam 新发售游戏", Icons.Outlined.SportsEsports, Modifier.weight(1f)) {
                starter("帮我找几款 Steam 最近发售的休闲游戏，有港区价格的话也列出来。")
            }
        }
        Spacer(Modifier.height(9.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Starter("查看正在直播的频道", Icons.Outlined.LiveTv, Modifier.weight(1f)) {
                starter("帮我看看有没有 GTA 6 主播正在直播，标明平台和实时来源。")
            }
            Starter("联网找游戏资讯", Icons.Outlined.TravelExplore, Modifier.weight(1f)) {
                starter("搜索最近一周值得关注的游戏资讯，附上来源链接。")
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun Starter(title: String, icon: ImageVector, modifier: Modifier, click: () -> Unit) {
    Surface(onClick = click, modifier = modifier.heightIn(min = 73.dp), shape = medium,
        color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(icon, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun Composer(draft: String, change: (String) -> Unit, state: UiState, projection: ProjectionState,
                     pick: () -> Unit, detach: () -> Unit, screen: () -> Unit, privacy: () -> Unit,
                     send: () -> Unit, stop: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val photo = state.attachment
    Surface(Modifier.fillMaxWidth().padding(start = 15.dp, end = 15.dp, top = 4.dp, bottom = 9.dp),
        shape = big, color = c.surface, border = BorderStroke(1.dp, c.outlineVariant)) {
        Column(Modifier.padding(horizontal = 13.dp, vertical = 8.dp)) {
            if (photo != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val bytes = remember(photo) { Base64.decode(photo.base64, Base64.DEFAULT) }
                    AsyncImage(bytes, "已选图片", Modifier.size(48.dp).clip(medium), contentScale = ContentScale.Crop)
                    Text("已选图片", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium)
                    IconButton(onClick = detach) { Icon(Icons.Outlined.Close, "移除图片") }
                }
            }
            BasicTextField(value = draft, onValueChange = change, maxLines = 5,
                modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
                    .heightIn(min = 31.dp).semantics { contentDescription = "消息输入" },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface), cursorBrush = SolidColor(c.primary),
                decorationBox = { inner ->
                    Box {
                        if (draft.isBlank()) Text("问点什么…", style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
                        inner()
                    }
                })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = pick, enabled = !state.busy) { Icon(Icons.Outlined.AddPhotoAlternate, "添加图片") }
                IconButton(onClick = screen) {
                    Icon(if (projection.active) Icons.AutoMirrored.Outlined.StopScreenShare else Icons.Outlined.ScreenshotMonitor,
                        "屏幕共享", tint = if (projection.active) c.error else c.onSurface)
                }
                IconButton(onClick = privacy, enabled = !state.busy) {
                    Icon(if (state.privateMode) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                        if (state.privateMode) "关闭临时对话" else "开启临时对话",
                        tint = if (state.privateMode) c.primary else c.onSurfaceVariant)
                }
                Spacer(Modifier.weight(1f))
                if (state.privateMode) Text("临时对话", color = c.primary, style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.width(9.dp))
                FilledIconButton(onClick = if (state.busy) stop else send, modifier = Modifier.size(43.dp),
                    enabled = state.busy || draft.isNotBlank() || photo != null) {
                    Icon(if (state.busy) Icons.Outlined.Stop else Icons.Outlined.ArrowUpward,
                        if (state.busy) "停止回复" else "发送")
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
                             automation: AutomationReport?, preview: (ResultCard) -> Unit) {
    val position = rememberLazyListState()
    val atBottom = !position.canScrollForward
    LaunchedEffect(state.conversation.turns.size, state.streaming.length, state.runningTools.size, state.cards.size, automation?.id) {
        if (atBottom || state.streaming.length == 1 || state.conversation.turns.lastOrNull()?.role == "user") {
            val last = position.layoutInfo.totalItemsCount - 1
            if (last >= 0) position.scrollToItem(last)
        }
    }
    LazyColumn(Modifier.fillMaxSize(), state = position, verticalArrangement = Arrangement.spacedBy(15.dp),
        contentPadding = PaddingValues(horizontal = 17.dp, vertical = 12.dp)) {
        items(state.conversation.turns, key = { it.id }) { turn -> TurnBubble(turn, open, preview) }
        if (state.runningTools.isNotEmpty() || state.busy && state.streaming.isBlank()) item("status") {
            ToolStatus(state.runningTools, state.busy)
        }
        if (state.busy && state.streaming.isNotBlank()) item("stream") {
            AssistantRow { Markdown(state.streaming, open) }
        }
        if (state.cards.isNotEmpty()) item("liveCards") { Cards(state.cards, open, preview) }
        if (state.error != null) item("error") {
            Row(Modifier.fillMaxWidth().clip(medium).background(MaterialTheme.colorScheme.errorContainer)
                .padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(state.error, Modifier.weight(1f).padding(vertical = 9.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                IconButton(onClick = dismiss) { Icon(Icons.Outlined.Close, "关闭提示") }
            }
        }
        if (!state.busy && automation != null) item("automation") {
            TurnBubble(Turn(role = "assistant", text = "自动任务 · ${automation.title}\n\n${automation.text}",
                usage = automation.usage, failure = automation.failure), open, preview)
        }
        item("bottom") { Spacer(Modifier.height(4.dp)) }
    }
}

@Composable
private fun TurnBubble(turn: Turn, open: (String) -> Unit, preview: (ResultCard) -> Unit) {
    val c = MaterialTheme.colorScheme
    if (turn.role == "user") {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Surface(Modifier.widthIn(max = 590.dp).fillMaxWidth(.88f), shape = RoundedCornerShape(21.dp, 21.dp, 5.dp, 21.dp),
                color = c.secondaryContainer, contentColor = c.onSecondaryContainer) {
                SelectionContainer(Modifier.padding(horizontal = 15.dp, vertical = 12.dp)) {
                    Text(turn.text, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AssistantRow { Markdown(turn.text, open) }
        if (turn.cards.isNotEmpty()) Cards(turn.cards, open, preview)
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
private fun AssistantRow(content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(29.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.AutoAwesome, "Andmore AI", Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Box(Modifier.weight(1f).padding(start = 10.dp, top = 2.dp)) { content() }
    }
}

@Composable
private fun ToolStatus(values: List<Progress>, busy: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    val errors = values.count { it.error != null }
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(medium).background(c.surfaceContainer)) {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 13.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Icon(Icons.Outlined.Checklist, null, Modifier.size(18.dp), tint = c.primary)
            Text(if (values.isEmpty()) "正在连接模型" else if (busy) "正在调用工具 · ${values.count { it.status == "running" }} 项进行中"
                else "工具记录 · ${values.size} 项${if (errors > 0) " · $errors 项需要关注" else ""}",
                Modifier.weight(1f).padding(start = 9.dp), style = MaterialTheme.typography.labelMedium)
            Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, "工具详情")
        }
        AnimatedVisibility(expanded || busy) {
            Column(Modifier.padding(start = 13.dp, end = 13.dp, bottom = 9.dp)) {
                values.forEach {
                    Text("${it.label} · ${it.error ?: if (it.status == "done") "完成" else "查询中"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (it.error == null) c.onSurfaceVariant else c.error)
                }
            }
        }
    }
}

@Composable
private fun Cards(cards: List<ResultCard>, open: (String) -> Unit, preview: (ResultCard) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        cards.forEach { card -> ResultTile(card, open) { preview(card) } }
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
}

@Composable
private fun ResultTile(card: ResultCard, open: (String) -> Unit, map: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val showImage = card.image?.takeIf(AppLinks::validHttps)
    Surface(shape = medium, border = BorderStroke(1.dp, c.outlineVariant), color = c.surface,
        onClick = { open(card.url) }, enabled = AppLinks.validHttps(card.url)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(11.dp), verticalAlignment = Alignment.Top) {
                if (showImage == null) {
                    Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(c.primaryContainer),
                        contentAlignment = Alignment.Center) { Icon(cardIcon(card.kind), null, tint = c.onPrimaryContainer, modifier = Modifier.size(21.dp)) }
                } else {
                    AsyncImage(showImage, null, Modifier.size(82.dp, 53.dp).clip(RoundedCornerShape(10.dp)).background(c.surfaceVariant),
                        contentScale = ContentScale.Crop)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text("${card.kind.label} · ${card.source}", style = MaterialTheme.typography.labelMedium, color = c.primary)
                    Text(card.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (card.subtitle.isNotBlank())
                        Text(card.subtitle, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                }
                Icon(Icons.AutoMirrored.Outlined.OpenInNew, "打开来源", Modifier.size(17.dp), tint = c.onSurfaceVariant)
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
private fun HistorySheet(state: UiState, vm: AndmoreViewModel, dismiss: () -> Unit) {
    var filter by rememberSaveable { mutableStateOf("") }
    var delete by remember { mutableStateOf<String?>(null) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(horizontal = 17.dp).heightIn(max = 560.dp).padding(bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("对话历史", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { vm.newChat(); dismiss() }) { Text("新建对话") }
        }
        OutlinedTextField(filter, { filter = it }, label = { Text("搜索对话") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), leadingIcon = { Icon(Icons.Outlined.Search, null) })
        Spacer(Modifier.height(8.dp))
        val entries = state.history.filter { e -> filter.isBlank() || e.title.contains(filter, true) || e.turns.any { it.text.contains(filter, true) } }
        if (entries.isEmpty()) Text(if (filter.isBlank()) "还没有保存的对话" else "没有匹配的对话",
            Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn {
            items(entries, key = { it.id }) { saved ->
                val date = remember(saved.updated) {
                    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                        .format(java.util.Date(saved.updated))
                }
                ListItem(headlineContent = { Text(saved.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(date) },
                    leadingContent = { Icon(Icons.Outlined.ChatBubbleOutline, null) },
                    trailingContent = {
                        Row {
                            IconButton(onClick = { name = saved.savedTitle; renaming = saved.id }) {
                                Icon(Icons.Outlined.Edit, "重命名对话")
                            }
                            IconButton(onClick = { delete = saved.id }) { Icon(Icons.Outlined.DeleteOutline, "删除对话") }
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
