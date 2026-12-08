package ai.andmore.ui

import ai.andmore.automation.AccessibilityStatus
import ai.andmore.automation.validNotificationPackage
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal data class AppChoice(val pkg: String, val title: String)

@Composable
internal fun ControlHeader(title: String, summary: String, icon: ImageVector) {
    val color = MaterialTheme.colorScheme
    val t = andmoreTokens
    Column(Modifier.fillMaxWidth().padding(horizontal = t.space(3), vertical = t.space(8)),
        verticalArrangement = Arrangement.spacedBy(t.space(9))) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(t.space(8))) {
            PrismMark(Modifier.size(18.dp))
            Text("ANDMORE / 工作台", color = color.primary, style = MaterialTheme.typography.labelMedium)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(t.space(8))) {
            Icon(icon, contentDescription = null, tint = color.primary, modifier = Modifier.size(23.dp))
            Text(title, color = color.onBackground, style = MaterialTheme.typography.headlineMedium)
        }
        Text(summary, color = color.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        HorizontalDivider(color = color.outlineVariant)
    }
}

@Composable
internal fun ControlSection(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val t = andmoreTokens
    Surface(modifier.fillMaxWidth(), shape = t.radius(), color = glassFill(), border = glassEdge()) {
        Column(Modifier.padding(t.space(16)), verticalArrangement = Arrangement.spacedBy(t.space(9))) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
internal fun PanelToggle(title: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled, role = Role.Switch,
            onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun PanelLink(label: String, description: String?, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(andmoreTokens.radius(-6)).clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 52.dp).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            description?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun AccessibilityRow(access: AccessibilityStatus, open: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val (title, supporting) = when (access) {
        AccessibilityStatus.READY -> "无障碍已连接" to "可检查已解锁的目标窗口"
        AccessibilityStatus.CONNECTING -> "等待系统连接" to "系统开关已开启，连接还未建立"
        AccessibilityStatus.OFF -> "系统无障碍已关闭" to "在系统设置中开启 Andmore 会话操作"
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Surface(shape = andmoreTokens.radius(-6), color = c.surfaceContainerHigh) {
            Icon(Icons.Outlined.AccessibilityNew, null, Modifier.padding(8.dp).size(20.dp),
                tint = if (access == AccessibilityStatus.READY) c.primary else c.onSurfaceVariant)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(supporting, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = open) { Text(if (access == AccessibilityStatus.OFF) "开启" else "管理") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppSelectionSheet(
    apps: List<AppChoice>,
    current: Set<String>,
    multiple: Boolean,
    ownPackage: String,
    dismiss: () -> Unit,
    apply: (Set<String>) -> Unit
) {
    var selected by remember(current) { mutableStateOf(current) }
    var query by rememberSaveable { mutableStateOf("") }
    val byPackage = apps.associateBy(AppChoice::pkg)
    val catalog = (apps + selected.filterNot { it in byPackage }.map { AppChoice(it, it) }).distinctBy(AppChoice::pkg)
    val keyword = query.trim()
    val results = if (keyword.isEmpty()) catalog else catalog.filter {
        it.title.contains(keyword, ignoreCase = true) || it.pkg.contains(keyword, ignoreCase = true)
    }
    val canAdd = multiple && validNotificationPackage(keyword) && '.' in keyword &&
        keyword != ownPackage && catalog.none { it.pkg == keyword }

    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (multiple) "选择通知来源" else "选择目标 App", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(query, { query = it.take(200) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                leadingIcon = { Icon(Icons.Outlined.Search, null) }, label = { Text("搜索名称或包名") },
                shape = andmoreTokens.radius(-2))
            if (canAdd) {
                TextButton(onClick = { selected = selected + keyword; query = "" }) {
                    Icon(Icons.Outlined.Add, null)
                    Text("添加 $keyword", Modifier.padding(start = 5.dp))
                }
            }
            if (results.isEmpty()) Text("没有匹配的 App", color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 365.dp)) {
                items(results, key = AppChoice::pkg) { app ->
                    val checked = app.pkg in selected
                    val action = {
                        if (multiple) selected = if (checked) selected - app.pkg else selected + app.pkg
                        else apply(setOf(app.pkg))
                    }
                    val row = if (multiple) Modifier.toggleable(checked, role = Role.Checkbox) { action() }
                        else Modifier.clickable(onClick = action)
                    ListItem(
                        headlineContent = { Text(app.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { if (app.pkg != app.title) Text(app.pkg, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingContent = {
                            Surface(shape = andmoreTokens.radius(-6),
                                color = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
                                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                    Text(app.title.take(1), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        },
                        trailingContent = { if (multiple) Checkbox(checked, onCheckedChange = null) else if (checked)
                            RadioButton(true, onClick = null) },
                        modifier = Modifier.clip(andmoreTokens.radius(-4)).then(row),
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface)
                    )
                }
            }
            if (multiple) Button(onClick = { apply(selected) }, modifier = Modifier.fillMaxWidth()) {
                Text("确认选择 · ${selected.size} 个 App")
            }
        }
    }
}
