package ai.andmore.ui

import ai.andmore.MainActivity
import ai.andmore.agent.serviceAttempt
import ai.andmore.agent.serviceMessage
import ai.andmore.control.ControlTarget
import ai.andmore.device.*
import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class WorkspacePage(val label: String) { FILES("文件"), APPS("应用"), DOWNLOADS("下载") }

@Composable
internal fun WorkspaceScreen(target: WorkspaceTarget, activity: MainActivity, close: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(if (target.kind == WorkspaceTarget.Kind.APP) WorkspacePage.APPS else WorkspacePage.FILES) }
    var path by rememberSaveable { mutableStateOf("/") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var appPackage by rememberSaveable { mutableStateOf(target.resource.takeIf { target.kind == WorkspaceTarget.Kind.APP }) }
    var query by rememberSaveable { mutableStateOf("") }
    var searched by rememberSaveable { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var allowed by remember { mutableStateOf(Environment.isExternalStorageManager()) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val t = andmoreTokens
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = Environment.isExternalStorageManager(); refresh++ }

    fun directory(value: String, focus: String? = null) {
        page = WorkspacePage.FILES
        path = value
        selected = focus
        searched = null
        query = ""
        error = null
    }

    fun showFile(hit: FileHit) {
        if (hit.directory) directory(hit.path)
        else directory(hit.path.substringBeforeLast('/', "/"), hit.path)
    }

    LaunchedEffect(target, allowed) {
        if (target.kind == WorkspaceTarget.Kind.FILE && target.resource != "/" && allowed) {
            serviceAttempt { activity.locateSharedFile(target.resource) }.onSuccess(::showFile)
                .onFailure { error = serviceMessage(it) }
        }
    }

    fun back() = when {
        page == WorkspacePage.APPS && appPackage != null -> { appPackage = null }
        page == WorkspacePage.FILES && searched != null -> { searched = null; query = ""; error = null }
        page == WorkspacePage.FILES && path != "/" -> directory(path.substringBeforeLast('/', "/").let { if (it == "Android") "/" else it })
        else -> close()
    }
    BackHandler(onBack = ::back)
    Column(Modifier.widthIn(max = 850.dp).fillMaxSize().padding(horizontal = t.space(16))) {
        Row(Modifier.fillMaxWidth().height(58.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
            Column(Modifier.weight(1f)) {
                Text("ANDMORE / 本机", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Text("文件与应用", style = MaterialTheme.typography.titleLarge)
            }
            IconButton(onClick = { refresh++ }) { Icon(Icons.Outlined.Refresh, "刷新") }
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
            WorkspacePage.entries.forEachIndexed { i, item ->
                SegmentedButton(selected = page == item, onClick = { page = item; error = null },
                    shape = SegmentedButtonDefaults.itemShape(i, WorkspacePage.entries.size)) { Text(item.label) }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 6.dp)) }
        when (page) {
            WorkspacePage.FILES -> if (!allowed) {
                Text("授予管理所有文件后，可以浏览共享存储和定位文件。", Modifier.padding(vertical = 12.dp))
                Button(onClick = activity::manageSharedFiles) { Text("打开文件权限设置") }
            } else FilesPane(activity, path, selected, query, searched, refresh,
                onQuery = { query = it }, search = { if (query.isNotBlank()) searched = query.trim() },
                directory = { directory(it) }, reveal = ::showFile, open = { file ->
                    scope.launch { serviceAttempt { activity.openSharedFile(file) }.onFailure { error = serviceMessage(it) } }
                })
            WorkspacePage.APPS -> AppsPane(activity, appPackage, refresh, { appPackage = it }, { directory(it) },
                { file -> scope.launch {
                    serviceAttempt { activity.locateSharedFile(file) }.onSuccess(::showFile).onFailure { error = serviceMessage(it) }
                } },
                { pkg -> runCatching { activity.showAppSettings(pkg) }.onFailure { error = serviceMessage(it) } })
            WorkspacePage.DOWNLOADS -> DownloadsPane(activity, refresh) { item ->
                if (allowed && item.path != null) scope.launch {
                    serviceAttempt { activity.locateSharedFile(item.path) }.onSuccess(::showFile)
                        .onFailure { error = serviceMessage(it) }
                } else runCatching { activity.openDownload(item.id) }.onFailure { error = serviceMessage(it) }
            }
        }
    }
}

@Composable
private fun FilesPane(activity: MainActivity, path: String, selected: String?, query: String, searched: String?,
                      refresh: Int, onQuery: (String) -> Unit, search: () -> Unit, directory: (String) -> Unit,
                      reveal: (FileHit) -> Unit, open: (String) -> Unit) {
    var error by remember(path, searched, refresh) { mutableStateOf<String?>(null) }
    var busy by remember(path, searched, refresh) { mutableStateOf(true) }
    var files by remember(path, searched, refresh) { mutableStateOf<List<FileHit>>(emptyList()) }
    var limited by remember(path, searched, refresh) { mutableStateOf(false) }
    var wanted by remember(path, searched, refresh) { mutableIntStateOf(120) }
    LaunchedEffect(path, searched, refresh, wanted) {
        // 按名称搜索当前目录及其子目录，浏览列表按页读取。
        serviceAttempt {
            if (searched != null) activity.findSharedFiles(searched, path)
            else activity.withSharedFiles { list(path, "", limit = wanted) }.let { listing ->
                FileSearch(listing.entries.map { row -> FileHit(
                    if (path == "/") row.name else "$path/${row.name}", row.directory, row.bytes) }, listing.truncated)
            }
        }.onSuccess { files = it.matches; limited = it.limited; error = null }
            .onFailure { error = serviceMessage(it) }
        busy = false
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { directory("/") }) { Text("共享存储") }
        if (path != "/") {
            var prefix = ""
            path.split('/').forEach { part ->
                prefix = listOf(prefix, part).filter { it.isNotBlank() }.joinToString("/")
                val jump = prefix
                Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (jump == "Android") Text("Android", Modifier.padding(horizontal = 6.dp))
                else TextButton(onClick = { directory(jump) }) { Text(part) }
            }
        }
    }
    if (path == "/" && searched == null) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            for ((label, folder) in listOf("下载" to "Download", "文档" to "Documents", "相册" to "DCIM", "应用媒体" to "Android/media"))
                AssistChip(onClick = { directory(folder) }, label = { Text(label) })
        }
    }
    OutlinedTextField(query, onQuery, label = { Text("搜索此目录及子目录") }, singleLine = true,
        trailingIcon = { IconButton(onClick = search, enabled = query.isNotBlank()) { Icon(Icons.Outlined.Search, "搜索") } },
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { search() }))
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primary)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp)) }
    selected?.let { file ->
        ElevatedCard(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
            ListItem(headlineContent = { Text(file.substringAfterLast('/')) }, supportingContent = { Text(file) },
                leadingContent = { Icon(Icons.Outlined.MyLocation, "已定位") },
                trailingContent = { TextButton(onClick = { open(file) }) { Text("打开") } },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.primaryContainer))
        }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        if (!busy && files.isEmpty() && error == null) item {
            Text(if (searched == null) "目录为空" else if (limited) "当前搜索范围内没有匹配项" else "没有找到匹配的文件",
                Modifier.padding(14.dp))
        }
        items(files, key = { it.path }) { item ->
            ListItem(headlineContent = { Text(item.path.substringAfterLast('/'), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                supportingContent = if (searched != null) ({ Text(item.path) }) else item.bytes?.let { bytes -> { Text(fileSize(bytes)) } },
                leadingContent = { Icon(if (item.directory) Icons.Outlined.Folder else Icons.Outlined.InsertDriveFile, null,
                    tint = MaterialTheme.colorScheme.primary) },
                modifier = Modifier.clickable { reveal(item) })
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
        }
        if (limited) item {
            if (searched == null) TextButton(onClick = { wanted += 120 }) { Text("继续加载") }
            else Text("搜索仅完成部分目录，可缩小范围或换更具体的名称。", Modifier.padding(10.dp))
        }
    }
}

@Composable
private fun AppsPane(activity: MainActivity, pkg: String?, refresh: Int, select: (String) -> Unit,
                     folder: (String) -> Unit, file: (String) -> Unit, settings: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf<String?>(null) }
    var lookup by remember(submitted, refresh) { mutableStateOf<AppLookup?>(null) }
    var detail by remember(pkg, refresh) { mutableStateOf<InstalledApp?>(null) }
    var apps by remember(refresh) { mutableStateOf<List<ControlTarget>?>(null) }
    var error by remember(pkg, refresh) { mutableStateOf<String?>(null) }
    LaunchedEffect(pkg, refresh) {
        serviceAttempt { if (pkg == null) apps = activity.workspace.apps() else detail = activity.installedApp(pkg) }
            .onFailure { error = serviceMessage(it) }
    }
    LaunchedEffect(submitted, refresh, pkg) {
        val term = submitted ?: return@LaunchedEffect
        if (pkg == null) serviceAttempt { activity.workspace.findApps(term, includeUsage = true) }
            .onSuccess { lookup = it; error = null }.onFailure { error = serviceMessage(it) }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(10.dp)); return }
    if (pkg == null) {
        val search = { if (text.isNotBlank()) submitted = text.trim() }
        OutlinedTextField(text, { text = it; if (it.isBlank()) submitted = null }, label = { Text("搜索应用名、拼音或包名") }, singleLine = true,
            trailingIcon = { IconButton(onClick = search, enabled = text.isNotBlank()) { Icon(Icons.Outlined.Search, "搜索应用") } },
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { search() }), modifier = Modifier.fillMaxWidth())
        if (submitted != null && lookup == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn {
            items(apps.orEmpty().takeIf { submitted == null }.orEmpty(), key = { it.pkg }) { app ->
                ListItem(headlineContent = { Text(app.title) }, supportingContent = { Text(app.pkg) },
                    leadingContent = { Icon(Icons.Outlined.Apps, null, tint = MaterialTheme.colorScheme.primary) },
                    modifier = Modifier.clickable { select(app.pkg) })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
            }
            lookup?.let { result ->
                items(result.apps, key = { it.pkg }) { app ->
                    ListItem(headlineContent = { Text(app.name) }, supportingContent = { Text("已安装 · ${app.pkg}") },
                        leadingContent = { Icon(Icons.Outlined.Apps, null) }, modifier = Modifier.clickable { select(app.pkg) })
                }
                items(result.files, key = { it.path }) { hit ->
                    ListItem(headlineContent = { Text(hit.path.substringAfterLast('/')) }, supportingContent = {
                        Text((if (hit.kind == "apk_manifest") "APK 清单匹配" else "共享应用目录") + " · ${hit.path}")
                    }, leadingContent = { Icon(Icons.Outlined.Folder, null) }, modifier = Modifier.clickable { file(hit.path) })
                }
                items(result.recent, key = { "recent-${it.pkg}" }) { usage ->
                    val time = java.time.Instant.ofEpochMilli(usage.at).atZone(java.time.ZoneId.systemDefault())
                        .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"))
                    ListItem(headlineContent = { Text("最近打开 · $time") }, supportingContent = { Text(usage.pkg) })
                }
                if (result.apps.isEmpty() && result.files.isEmpty() && result.recent.isEmpty()) item {
                    Text("当前可查范围内没有匹配的应用记录。", Modifier.padding(10.dp))
                }
                if (!result.storageAllowed || !result.usageAllowed || result.limited) item {
                    Column(Modifier.padding(top = 8.dp)) {
                        if (!result.storageAllowed) TextButton(onClick = activity::manageSharedFiles) { Text("授权后核查 APK 和共享目录") }
                        if (!result.usageAllowed) TextButton(onClick = activity::openAppUsageAccess) { Text("授权后核查近期打开记录") }
                        if (result.limited) Text("文件扫描达到范围上限。", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    } else detail?.let { app ->
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(app.name, style = MaterialTheme.typography.headlineSmall)
            Text(app.pkg + if (app.version.isBlank()) "" else " · ${app.version}")
            Text("APK 安装位置", style = MaterialTheme.typography.titleMedium)
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text((listOf(app.apk) + app.splitApks).joinToString("\n"), style = MaterialTheme.typography.bodyMedium)
            }
            Text("Android 应用私有数据由系统保护。", style = MaterialTheme.typography.bodySmall)
            app.publicFolder?.let { Button(onClick = { folder(it) }) { Text("浏览应用媒体目录") } }
            OutlinedButton(onClick = { settings(app.pkg) }) { Text("打开系统应用详情") }
        }
    }
    if (pkg == null && apps == null || pkg != null && detail == null) LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun DownloadsPane(activity: MainActivity, refresh: Int, open: (BackgroundDownload) -> Unit) {
    var items by remember { mutableStateOf<List<BackgroundDownload>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(refresh) {
        do {
            serviceAttempt { activity.workspace.downloads() }.onSuccess { items = it; error = null }
                .onFailure { error = serviceMessage(it) }
            if (items.orEmpty().any { !it.done && !it.failed }) delay(1_500) else break
        } while (true)
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (items == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (items?.isEmpty() == true) Text("暂无后台下载", Modifier.padding(14.dp))
    LazyColumn {
        items(items.orEmpty(), key = { it.id }) { item ->
            ListItem(headlineContent = { Text(item.name) }, supportingContent = {
                Column {
                    Text("${item.status} · #${item.id}")
                    item.path?.let { Text(it) }
                    if (!item.done && !item.failed) item.total?.let { total ->
                        LinearProgressIndicator(progress = { (item.bytes.toFloat() / total).coerceIn(0f, 1f) })
                    }
                }
            }, leadingContent = { Icon(Icons.Outlined.Download, null, tint = MaterialTheme.colorScheme.primary) },
                modifier = if (item.done) Modifier.clickable { open(item) } else Modifier)
            HorizontalDivider()
        }
    }
}

private fun fileSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "%.1f MB".format(bytes / (1024.0 * 1024))
}
