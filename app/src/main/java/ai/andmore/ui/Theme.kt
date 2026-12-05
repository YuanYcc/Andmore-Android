package ai.andmore.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val light = lightColorScheme(
    primary = Color(0xff285741), onPrimary = Color.White, primaryContainer = Color(0xffd4efcb),
    onPrimaryContainer = Color(0xff142d20), secondary = Color(0xff4e627c),
    secondaryContainer = Color(0xffe1eafa), onSecondaryContainer = Color(0xff263750),
    tertiary = Color(0xff75552b), tertiaryContainer = Color(0xfff6ebd4), onTertiaryContainer = Color(0xff493419),
    background = Color(0xfff5f7f1), onBackground = Color(0xff18241d),
    surface = Color(0xfffcfdf8), onSurface = Color(0xff18241d),
    surfaceVariant = Color(0xffe7eee6), onSurfaceVariant = Color(0xff55635a),
    outline = Color(0xff6b7c70), outlineVariant = Color(0xffd8e1d8),
    surfaceContainer = Color(0xffedf1e9), surfaceContainerHigh = Color(0xffe8eee6)
)
private val dark = darkColorScheme(
    primary = Color(0xffc5f4a0), onPrimary = Color(0xff19301e), primaryContainer = Color(0xff2a452f),
    onPrimaryContainer = Color(0xffdcf4d5), secondary = Color(0xffb8cceb),
    secondaryContainer = Color(0xff29374b), onSecondaryContainer = Color(0xffdce8fc),
    tertiary = Color(0xfff4d495), tertiaryContainer = Color(0xff493b29), onTertiaryContainer = Color(0xfff6e7ca),
    background = Color(0xff101914), onBackground = Color(0xffedf3ea),
    surface = Color(0xff17221c), onSurface = Color(0xffedf3ea),
    surfaceVariant = Color(0xff25342b), onSurfaceVariant = Color(0xffaebfb2),
    outline = Color(0xff778b7c), outlineVariant = Color(0xff30413a),
    surfaceContainer = Color(0xff1c2a22), surfaceContainerHigh = Color(0xff233229)
)
private val type = Typography(
    displaySmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 38.sp, lineHeight = 50.sp, letterSpacing = (-1.2).sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 39.sp, letterSpacing = (-.65).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 30.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 24.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 26.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 18.sp)
)

@Composable
fun AndmoreTheme(mode: String, content: @Composable () -> Unit) {
    val night = mode == "深色" || mode != "浅色" && isSystemInDarkTheme()
    MaterialTheme(colorScheme = if (night) dark else light, typography = type, content = content)
}
