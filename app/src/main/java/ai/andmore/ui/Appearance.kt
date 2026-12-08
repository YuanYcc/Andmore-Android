package ai.andmore.ui

import kotlin.math.pow
import kotlin.math.roundToInt

internal enum class AppearanceMode(val label: String) {
    SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色");

    fun isDark(systemDark: Boolean) = this == DARK || (this == SYSTEM && systemDark)

    companion object {
        fun fromLegacy(value: String) = when (value) {
            "浅色" -> LIGHT
            "深色" -> DARK
            else -> SYSTEM
        }
    }
}

internal enum class MaterialStyle(val label: String) { GLASS("液态玻璃"), MINIMAL("简约"), SOLID("纯色") }
internal enum class ThemePreset(val label: String, val rgb: Int) {
    ICE("冰蓝", 0x3067bb), MINT("淡薄荷", 0x25836f), LILAC("淡紫", 0x8059ac), SILVER("银白", 0x5f687f)
}
internal enum class InterfaceDensity(val label: String, val factor: Float) {
    COMPACT("紧凑", .84f), COMFORTABLE("舒适", 1f), SPACIOUS("宽松", 1.20f)
}

internal data class Appearance(
    val mode: AppearanceMode? = null,
    val material: MaterialStyle = MaterialStyle.GLASS,
    val preset: ThemePreset = ThemePreset.ICE,
    val accent: Int? = null,
    val background: Int? = null,
    val wallpaper: String? = null,
    val opacity: Float = .88f,
    val blur: Float = 12f,
    val radius: Float = 18f,
    val font: Float = 1f,
    val density: InterfaceDensity = InterfaceDensity.COMFORTABLE,
    val animations: Boolean = true,
    val motion: Float = .75f
) {
    fun sanitized() = copy(
        accent = accent?.takeIf { it in 0..0xffffff },
        background = background?.takeIf { it in 0..0xffffff },
        wallpaper = wallpaper?.takeIf { WALLPAPER_FILE.matches(it) },
        opacity = opacity.finiteLimit(.72f, 1f, .88f),
        blur = blur.finiteLimit(0f, 24f, 12f),
        radius = radius.finiteLimit(4f, 28f, 18f),
        font = font.finiteLimit(.90f, 1.35f, 1f),
        motion = motion.finiteLimit(0f, 1f, .75f)
    )

    companion object { val WALLPAPER_FILE = Regex("^ambient-[a-f0-9-]{36}\\.jpg$") }
}

private fun Float.finiteLimit(lo: Float, hi: Float, default: Float) =
    if (isFinite()) coerceIn(lo, hi) else default

internal fun parseThemeRgb(input: String): Int? =
    input.trim().removePrefix("#").takeIf {
        it.length == 6 && it.all { ch -> ch in '0'..'9' || ch.lowercaseChar() in 'a'..'f' }
    }?.toIntOrNull(16)

internal fun themeHex(rgb: Int) = "#" + rgb.toString(16).uppercase().padStart(6, '0')

internal fun mixThemeRgb(from: Int, to: Int, ratio: Float): Int {
    val fraction = ratio.coerceIn(0f, 1f)
    fun channel(shift: Int): Int {
        val a = from shr shift and 255
        val b = to shr shift and 255
        return (a + (b - a) * fraction).roundToInt() shl shift
    }
    return channel(16) or channel(8) or channel(0)
}

internal fun contrastTheme(a: Int, b: Int): Double {
    fun luminance(rgb: Int): Double {
        fun channel(shift: Int): Double {
            val v = (rgb shr shift and 255) / 255.0
            return if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
        }
        return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
    }
    val x = luminance(a)
    val y = luminance(b)
    return (maxOf(x, y) + .05) / (minOf(x, y) + .05)
}

internal fun accessibleThemeBackground(rgb: Int, dark: Boolean, mutedForeground: Int): Int {
    val destination = if (dark) 0x0d1625 else 0xf6f9ff
    for (step in 0..32) {
        val candidate = mixThemeRgb(rgb, destination, step / 32f)
        // Retain extra contrast margin for the optional wallpaper underneath labels.
        if (contrastTheme(candidate, mutedForeground) >= 6.5) return candidate
    }
    return destination
}

internal fun accessibleThemeAccent(rgb: Int, dark: Boolean, surface: Int, foreground: Int, background: Int = surface): Int {
    val destination = if (dark) 0xffffff else 0x071222
    val seed = mixThemeRgb(rgb, destination, if (dark) .35f else .05f)
    for (step in 0..20) {
        val candidate = mixThemeRgb(seed, destination, step / 20f)
        if (contrastTheme(candidate, surface) >= 4.5 && contrastTheme(candidate, foreground) >= 4.5 &&
            contrastTheme(candidate, background) >= 4.5)
            return candidate
    }
    return destination
}

internal fun resolvedMaterial(style: MaterialStyle, constrained: Boolean) =
    if (constrained && style == MaterialStyle.GLASS) MaterialStyle.MINIMAL else style
