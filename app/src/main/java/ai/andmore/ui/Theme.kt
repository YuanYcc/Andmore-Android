package ai.andmore.ui

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import java.io.File

internal data class ThemeTokens(
    val dark: Boolean,
    val style: MaterialStyle,
    val appearance: Appearance,
    val limited: Boolean
) {
    val isGlass get() = style == MaterialStyle.GLASS
    fun radius(delta: Int = 0) = RoundedCornerShape((appearance.radius + delta).coerceIn(3f, 32f).dp)
    fun space(value: Int) = (value * appearance.density.factor).dp
    fun time(duration: Int) =
        if (!appearance.animations || limited) 0 else (duration * appearance.motion).toInt()
    fun enter() = fadeIn(tween(time(180)))
    fun exit() = fadeOut(tween(time(135)))
}

private val LocalTokens = staticCompositionLocalOf { ThemeTokens(false, MaterialStyle.GLASS, Appearance(), false) }
internal val andmoreTokens: ThemeTokens
    @Composable @ReadOnlyComposable get() = LocalTokens.current

private fun rgb(value: Int) = Color(0xff000000.toInt() or value)

private fun makeScheme(v: Appearance, dark: Boolean): ColorScheme {
    val sample = v.accent ?: v.preset.rgb
    val ink = if (dark) 0xe9f1ff else 0x15243b
    val muted = if (dark) 0xb5c5db else 0x42566d
    val surface = if (dark) 0x121c2c else 0xf8fbff
    val background = v.background?.let { accessibleThemeBackground(it, dark, muted) }
        ?: mixThemeRgb(if (dark) 0x0d1625 else 0xeaf2fd, v.preset.rgb, if (dark) .10f else .11f)
    val primary = rgb(accessibleThemeAccent(sample, dark, surface, if (dark) 0x091426 else 0xffffff, background))
    val onPrimary = rgb(if (dark) 0x091426 else 0xffffff)
    val secondary = rgb(if (dark) 0xb5c6de else 0x39536d)
    val tertiary = rgb(if (dark) 0xbdc3f5 else 0x524887)
    fun tone(toward: Int, level: Float) = rgb(mixThemeRgb(surface, toward, level))
    val primaryContainer = tone(sample, if (dark) .26f else .15f)
    val secondaryContainer = tone(if (dark) 0x506b90 else 0x6c9bcb, if (dark) .40f else .17f)
    val tertiaryContainer = tone(if (dark) 0x585d99 else 0x9da5e8, if (dark) .36f else .17f)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = primary, onPrimary = onPrimary, primaryContainer = primaryContainer, onPrimaryContainer = rgb(ink),
        secondary = secondary, onSecondary = onPrimary, secondaryContainer = secondaryContainer, onSecondaryContainer = rgb(ink),
        tertiary = tertiary, onTertiary = onPrimary, tertiaryContainer = tertiaryContainer, onTertiaryContainer = rgb(ink),
        background = rgb(background), onBackground = rgb(ink),
        surface = rgb(surface), onSurface = rgb(ink), surfaceTint = primary,
        surfaceVariant = tone(0x7291b5, if (dark) .25f else .14f), onSurfaceVariant = rgb(muted),
        outline = rgb(if (dark) 0x7d91ad else 0x536d8a),
        outlineVariant = tone(0x7291b5, if (dark) .40f else .30f),
        surfaceBright = tone(0xffffff, if (dark) .10f else .6f), surfaceDim = tone(0x7291b5, .16f),
        surfaceContainer = tone(sample, if (dark) .13f else .08f), surfaceContainerHigh = tone(sample, if (dark) .19f else .13f),
        surfaceContainerHighest = tone(sample, if (dark) .23f else .16f),
        surfaceContainerLow = tone(sample, if (dark) .10f else .05f),
        surfaceContainerLowest = rgb(if (dark) 0x0e1725 else 0xffffff),
        inverseSurface = rgb(if (dark) 0xe7effa else 0x26344a),
        inverseOnSurface = rgb(if (dark) 0x142338 else 0xf3f8ff),
        inversePrimary = rgb(if (dark) 0x2759a2 else 0xb3d0ff)
    )
}

private fun typography(scale: Float): Typography {
    fun text(size: Int, height: Int, weight: FontWeight = FontWeight.Normal, tracking: Float = 0f) =
        TextStyle(fontSize = (size * scale).sp, lineHeight = (height * scale).sp,
            fontWeight = weight, letterSpacing = (tracking * scale).sp)
    return Typography(
        displayLarge = text(54, 62, FontWeight.SemiBold, -1.9f),
        displayMedium = text(44, 53, FontWeight.SemiBold, -1.4f),
        displaySmall = text(37, 46, FontWeight.SemiBold, -1.2f),
        headlineLarge = text(31, 39, FontWeight.SemiBold, -.65f),
        headlineMedium = text(27, 36, FontWeight.SemiBold, -.5f),
        headlineSmall = text(23, 31, FontWeight.SemiBold, -.3f),
        titleLarge = text(21, 29, FontWeight.SemiBold),
        titleMedium = text(16, 23, FontWeight.SemiBold),
        titleSmall = text(14, 21, FontWeight.Medium),
        bodyLarge = text(16, 25),
        bodyMedium = text(14, 22),
        bodySmall = text(12, 18),
        labelLarge = text(14, 20, FontWeight.Medium),
        labelMedium = text(12, 17, FontWeight.Medium),
        labelSmall = text(11, 16, FontWeight.Medium)
    )
}

@Composable
private fun rememberEffectsLimited(): Boolean {
    val context = LocalContext.current.applicationContext
    val activity = remember(context) { context.getSystemService(ActivityManager::class.java) }
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    val lowMemory = activity?.isLowRamDevice == true
    var batterySaver by remember(power) { mutableStateOf(power?.isPowerSaveMode == true) }
    DisposableEffect(context, power) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) { batterySaver = power?.isPowerSaveMode == true }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        batterySaver = power?.isPowerSaveMode == true
        onDispose { context.unregisterReceiver(receiver) }
    }
    return lowMemory || batterySaver
}

@Composable
internal fun AndmoreTheme(config: Appearance, night: Boolean, content: @Composable () -> Unit) {
    val limited = rememberEffectsLimited()
    val style = resolvedMaterial(config.material, limited)
    val tokens = remember(config, night, limited) { ThemeTokens(night, style, config, limited) }
    val scheme = remember(config.accent, config.preset, config.background, night) { makeScheme(config, night) }
    val type = remember(config.font) { typography(config.font) }
    val shapes = remember(config.radius) {
        Shapes(extraSmall = tokens.radius(-12), small = tokens.radius(-8), medium = tokens.radius(-3),
            large = tokens.radius(), extraLarge = tokens.radius(6))
    }
    CompositionLocalProvider(LocalTokens provides tokens) {
        MaterialTheme(colorScheme = scheme, typography = type, shapes = shapes, content = content)
    }
}

@Composable
internal fun AndmoreBackdrop(file: File?, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val token = andmoreTokens
    val c = MaterialTheme.colorScheme
    val custom = token.appearance.background?.let(::rgb)
    val ambient = custom ?: rgb(token.appearance.preset.rgb)
    val strength = if (token.dark) .18f else .14f
    Box(modifier.background(c.background)) {
        if (token.isGlass) {
            val diffusion = token.appearance.blur / 24f
            Box(Modifier.matchParentSize().drawWithCache {
                val wide = size.maxDimension
                val prism = Brush.radialGradient(listOf(ambient.copy(alpha = strength), Color.Transparent),
                    center = Offset(size.width * .83f, size.height * .10f), radius = wide * (.42f + diffusion * .20f))
                val rim = Brush.radialGradient(listOf(c.secondary.copy(alpha = strength * .70f), Color.Transparent),
                    center = Offset(size.width * .05f, size.height * .66f), radius = wide * .55f)
                onDrawBehind { drawRect(prism); drawRect(rim) }
            })
        }
        if (file != null && token.style != MaterialStyle.SOLID) {
            val radius = if (token.isGlass) token.appearance.blur else 0f
            val layer = Modifier.matchParentSize()
            AsyncImage(file, contentDescription = null, modifier = if (radius > 0f) layer.blur(radius.dp) else layer,
                contentScale = ContentScale.Crop, alpha = if (token.limited) .07f else .12f)
        }
        content()
    }
}

@Composable
internal fun glassFill(): Color {
    val token = andmoreTokens
    val c = MaterialTheme.colorScheme
    return if (token.isGlass) c.surface.copy(alpha = token.appearance.opacity) else c.surface
}

@Composable
internal fun glassEdge(): BorderStroke {
    val t = andmoreTokens
    val c = MaterialTheme.colorScheme
    return if (t.isGlass) BorderStroke(1.dp, Brush.linearGradient(
        listOf(rgb(if (t.dark) 0x94b4e5 else 0xffffff).copy(alpha = if (t.dark) .32f else .93f),
            c.outlineVariant.copy(alpha = .64f))))
    else BorderStroke(1.dp, c.outlineVariant)
}

/** The small cut crystal from the Andmore shell, not a system assistant glyph. */
@Composable
internal fun PrismMark(modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val form = Path().apply {
            moveTo(.48f*w, .04f*h)
            lineTo(.73f*w, .34f*h)
            lineTo(.96f*w, .49f*h)
            lineTo(.60f*w, .68f*h)
            lineTo(.47f*w, .97f*h)
            lineTo(.32f*w, .67f*h)
            lineTo(.04f*w, .50f*h)
            lineTo(.31f*w, .32f*h)
            close()
        }
        drawPath(form, c.primary)
        val facet = Path().apply {
            moveTo(.48f*w, .04f*h)
            lineTo(.49f*w, .47f*h)
            lineTo(.96f*w, .49f*h)
            lineTo(.73f*w, .34f*h)
            close()
        }
        drawPath(facet, c.onPrimary.copy(alpha = .36f))
    }
}
