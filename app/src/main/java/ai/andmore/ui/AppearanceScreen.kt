package ai.andmore.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.roundToInt

@Composable
internal fun AppearanceScreen(
    appearance: Appearance,
    legacyMode: AppearanceMode,
    wallpaper: File?,
    onChange: (Appearance, Boolean) -> Unit,
    pickImage: () -> Unit,
    removeImage: () -> Unit,
    reset: () -> Unit
) {
    val tokens = andmoreTokens
    val c = MaterialTheme.colorScheme
    Text("外观工作室", style = MaterialTheme.typography.headlineMedium)
    Text("这里的预览会即时同步到聊天、设置和工作区。外观仅保存在这台设备。",
        style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
    if (tokens.limited && appearance.material == MaterialStyle.GLASS) {
        Text("低内存或省电模式已启用：暂用轻量材质，不模糊背景。", color = c.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall)
    }
    Surface(shape = tokens.radius(3), color = c.surface, border = glassEdge()) {
        Box(Modifier.clip(tokens.radius(3)).fillMaxWidth()) {
            AndmoreBackdrop(wallpaper, Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().heightIn(min = 128.dp).padding(tokens.space(14)), verticalArrangement = Arrangement.spacedBy(tokens.space(8))) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Outlined.AutoAwesome, null, tint = c.primary, modifier = Modifier.size(17.dp))
                        Text("实时预览", style = MaterialTheme.typography.labelLarge)
                    }
                    Surface(shape = tokens.radius(-1), color = c.secondaryContainer,
                        modifier = Modifier.align(Alignment.End)) {
                        Text("我们从这里开始。", Modifier.padding(horizontal = tokens.space(10), vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall, color = c.onSecondaryContainer)
                    }
                    Surface(shape = tokens.radius(), color = glassFill(), border = glassEdge()) {
                        Text("打字、工具与界面，都是你的节奏。", Modifier.padding(horizontal = tokens.space(10), vertical = 5.dp),
                            style = MaterialTheme.typography.bodySmall, color = c.onSurface)
                    }
                }
            }
        }
    }
    ControlSection("明暗模式") {
        AppearanceChoices(AppearanceMode.entries, appearance.mode ?: legacyMode, AppearanceMode::label) {
            onChange(appearance.copy(mode = it), true)
        }
    }
    ControlSection("材质") {
        AppearanceChoices(MaterialStyle.entries, appearance.material, MaterialStyle::label) {
            onChange(appearance.copy(material = it), true)
        }
        val glass = appearance.material == MaterialStyle.GLASS
        Text(if (glass) "液态玻璃使用高光描边、半透明表面和背景扩散；前景文字始终保持清晰。"
            else if (appearance.material == MaterialStyle.MINIMAL) "简约材质保留背景图和主题色，关闭表面透光与模糊。"
            else "纯色材质仅显示主题背景色，不渲染背景图。", style = MaterialTheme.typography.bodyMedium)
        TuningSlider("玻璃不透明度", "${(appearance.opacity * 100).roundToInt()}%", appearance.opacity, .72f..1f, glass,
            { onChange(appearance.copy(opacity = it), false) }, { onChange(appearance.copy(opacity = it), true) })
        TuningSlider("背景模糊", "${appearance.blur.roundToInt()} dp", appearance.blur, 0f..24f,
            glass && !tokens.limited, { onChange(appearance.copy(blur = it), false) }, { onChange(appearance.copy(blur = it), true) })
    }
    ControlSection("色调与背景") {
        AppearanceChoices(ThemePreset.entries, appearance.preset, ThemePreset::label) {
            onChange(appearance.copy(preset = it, accent = null), true)
        }
        ColorOption("强调色", appearance.accent) { onChange(appearance.copy(accent = it), true) }
        ColorOption("背景色", appearance.background) { onChange(appearance.copy(background = it), true) }
        Text("自定义色会按当前明暗模式保留文字对比度。", style = MaterialTheme.typography.bodySmall,
            color = c.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = pickImage, modifier = Modifier.weight(1f, fill = false)) {
                Icon(Icons.Outlined.Wallpaper, null, Modifier.size(17.dp))
                Text(if (appearance.wallpaper == null) "选择本地背景图" else "更换背景图", Modifier.padding(start = 6.dp))
            }
            if (appearance.wallpaper != null) TextButton(onClick = removeImage) { Text("移除背景图") }
        }
    }
    ControlSection("阅读与布局") {
        AppearanceChoices(InterfaceDensity.entries, appearance.density, InterfaceDensity::label) {
            onChange(appearance.copy(density = it), true)
        }
        TuningSlider("卡片圆角", "${appearance.radius.roundToInt()} dp", appearance.radius, 4f..28f, true,
            { onChange(appearance.copy(radius = it), false) }, { onChange(appearance.copy(radius = it), true) })
        TuningSlider("字号", "${(appearance.font * 100).roundToInt()}%", appearance.font, .90f..1.35f, true,
            { onChange(appearance.copy(font = it), false) }, { onChange(appearance.copy(font = it), true) })
        Text("系统的无障碍字号仍会在这个比例上生效。", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
    }
    ControlSection("动效") {
        PanelToggle("启用动效", appearance.animations) { onChange(appearance.copy(animations = it), true) }
        TuningSlider("动效强度", "${(appearance.motion * 100).roundToInt()}%", appearance.motion, 0f..1f,
            appearance.animations && !tokens.limited,
            { onChange(appearance.copy(motion = it), false) }, { onChange(appearance.copy(motion = it), true) })
    }
    TextButton(onClick = reset) { Text("恢复默认外观") }
}

@Composable
private fun <T> AppearanceChoices(options: List<T>, selected: T, title: (T) -> String, change: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        options.forEach { value ->
            FilterChip(selected == value, onClick = { change(value) }, label = { Text(title(value)) })
        }
    }
}

@Composable
private fun TuningSlider(label: String, valueLabel: String, value: Float, range: ClosedFloatingPointRange<Float>,
                         enabled: Boolean, onChange: (Float) -> Unit, save: (Float) -> Unit) {
    val tokens = andmoreTokens
    val titleColor = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(tokens.space(6))) {
        Text(label, Modifier.weight(1f), color = titleColor, style = MaterialTheme.typography.bodyMedium)
        Text(valueLabel, color = titleColor, style = MaterialTheme.typography.labelMedium)
    }
    val commit by rememberUpdatedState(save)
    val sliderValue = remember { mutableFloatStateOf(value) }
    Slider(value, { sliderValue.floatValue = it; onChange(it) }, modifier = Modifier.fillMaxWidth(), enabled = enabled,
        valueRange = range, onValueChangeFinished = { commit(sliderValue.floatValue) })
}

@Composable
private fun ColorOption(label: String, rgb: Int?, change: (Int?) -> Unit) {
    var entry by rememberSaveable { mutableStateOf(rgb?.let(::themeHex).orEmpty()) }
    LaunchedEffect(rgb) {
        val parsed = parseThemeRgb(entry)
        if (rgb == null || parsed != rgb) entry = rgb?.let(::themeHex).orEmpty()
    }
    val valid = parseThemeRgb(entry)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        OutlinedTextField(entry, { input ->
            entry = input.take(7)
            parseThemeRgb(entry)?.let(change)
        }, singleLine = true, modifier = Modifier.weight(1f), label = { Text(label) },
            placeholder = { Text("#A7C8F8") }, isError = entry.isNotBlank() && valid == null,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            leadingIcon = if (rgb == null) null else {
                { Box(Modifier.size(20.dp).clip(andmoreTokens.radius(-12)).background(Color(0xff000000.toInt() or rgb))) }
            },
            supportingText = if (entry.isNotBlank() && valid == null) { { Text("请输入 6 位十六进制颜色") } } else null)
        if (rgb != null || entry.isNotEmpty()) TextButton(onClick = { entry = ""; change(null) }) { Text("默认") }
    }
}
