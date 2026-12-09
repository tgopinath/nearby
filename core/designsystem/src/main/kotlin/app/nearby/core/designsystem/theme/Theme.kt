package app.nearby.core.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nearby.core.designsystem.R

// ------------------------------------------------------------------ color tokens
@Immutable
data class NearbyColors(
    val background: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val accent: Color,
    val accentSecondary: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val text: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val border: Color,
    val onAccent: Color,
    val scrim: Color,
    val isDark: Boolean,
) {
    val accentGradient get() = Brush.linearGradient(listOf(accent, accentSecondary))
    val coverScrim get() = Brush.verticalGradient(0f to Color.Transparent, 0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.78f))
}

object NearbyPalette {
    val Ink = Color(0xFF101114)
    val Graphite = Color(0xFF1B1D23)
    val GraphiteRaised = Color(0xFF23262E)
    val Violet = Color(0xFF8B5CF6)
    val Coral = Color(0xFFFF7A59)
    val Mint = Color(0xFF31C48D)
    val Amber = Color(0xFFF5B544)
    val Rose = Color(0xFFF2545B)
    val White = Color(0xFFFFFFFF)
    val Zinc = Color(0xFFA1A1AA)
    val Border = Color(0xFF30323A)
}

val DarkNearbyColors = NearbyColors(
    background = NearbyPalette.Ink, surface = NearbyPalette.Graphite, surfaceRaised = NearbyPalette.GraphiteRaised,
    accent = NearbyPalette.Violet, accentSecondary = NearbyPalette.Coral, success = NearbyPalette.Mint, warning = NearbyPalette.Amber,
    danger = NearbyPalette.Rose, text = NearbyPalette.White, textSecondary = NearbyPalette.Zinc, textTertiary = Color(0xFF71717A),
    border = NearbyPalette.Border, onAccent = Color.White, scrim = Color.Black.copy(alpha = 0.6f), isDark = true,
)

val LightNearbyColors = NearbyColors(
    background = Color(0xFFF7F7FA), surface = Color.White, surfaceRaised = Color(0xFFF0F0F5),
    accent = Color(0xFF7C3AED), accentSecondary = Color(0xFFF2643F), success = Color(0xFF16A36F), warning = Color(0xFFC98A12),
    danger = Color(0xFFD93B42), text = Color(0xFF101114), textSecondary = Color(0xFF5B5B66), textTertiary = Color(0xFF8A8A96),
    border = Color(0xFFE3E3EA), onAccent = Color.White, scrim = Color.Black.copy(alpha = 0.45f), isDark = false,
)

// ------------------------------------------------------------------ typography tokens
val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

@Immutable
data class NearbyType(
    val display: TextStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-0.8).sp),
    val headline: TextStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.5).sp),
    val title: TextStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.3).sp),
    val titleSmall: TextStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = (-0.1).sp),
    val body: TextStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
    val bodySmall: TextStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
    val label: TextStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp),
    val labelSmall: TextStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.1.sp),
    val overline: TextStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.8.sp),
)

// ------------------------------------------------------------------ spacing & radius tokens (8dp system)
object Spacing {
    val xxs: Dp = 2.dp
    val xs: Dp = 4.dp
    val sm: Dp = 8.dp
    val md: Dp = 16.dp
    val lg: Dp = 24.dp
    val xl: Dp = 32.dp
    val xxl: Dp = 48.dp
    val gutter: Dp = 16.dp
}

object Radius {
    val card = RoundedCornerShape(20.dp)       // 18–22dp per spec
    val cardLarge = RoundedCornerShape(22.dp)
    val cardSmall = RoundedCornerShape(18.dp)
    val button = RoundedCornerShape(14.dp)
    val input = RoundedCornerShape(14.dp)
    val chip = RoundedCornerShape(50)
    val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val badge = RoundedCornerShape(8.dp)
}

val LocalNearbyColors = staticCompositionLocalOf { DarkNearbyColors }
val LocalNearbyType = staticCompositionLocalOf { NearbyType() }

object NearbyTheme {
    val colors: NearbyColors @Composable get() = LocalNearbyColors.current
    val type: NearbyType @Composable get() = LocalNearbyType.current
}

enum class ThemeMode { SYSTEM, DARK, LIGHT }

@Composable
fun NearbyTheme(mode: ThemeMode = ThemeMode.DARK, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }
    val c = if (dark) DarkNearbyColors else LightNearbyColors
    val t = NearbyType()
    val scheme = if (dark) darkColorScheme(
        primary = c.accent, onPrimary = c.onAccent, secondary = c.accentSecondary, onSecondary = Color.White, tertiary = c.success,
        background = c.background, onBackground = c.text, surface = c.surface, onSurface = c.text, surfaceVariant = c.surfaceRaised,
        onSurfaceVariant = c.textSecondary, outline = c.border, outlineVariant = c.border, error = c.danger,
        surfaceContainer = c.surface, surfaceContainerHigh = c.surfaceRaised, surfaceContainerHighest = c.surfaceRaised, surfaceContainerLow = c.surface,
        inverseSurface = Color.White, inverseOnSurface = NearbyPalette.Ink,
    ) else lightColorScheme(
        primary = c.accent, onPrimary = c.onAccent, secondary = c.accentSecondary, onSecondary = Color.White, tertiary = c.success,
        background = c.background, onBackground = c.text, surface = c.surface, onSurface = c.text, surfaceVariant = c.surfaceRaised,
        onSurfaceVariant = c.textSecondary, outline = c.border, outlineVariant = c.border, error = c.danger,
        surfaceContainer = c.surface, surfaceContainerHigh = c.surfaceRaised, surfaceContainerHighest = c.surfaceRaised, surfaceContainerLow = c.surface,
    )
    val typography = Typography(
        displayLarge = t.display, headlineMedium = t.headline, titleLarge = t.title, titleMedium = t.titleSmall,
        bodyLarge = t.body, bodyMedium = t.body, bodySmall = t.bodySmall, labelLarge = t.label, labelMedium = t.labelSmall, labelSmall = t.overline,
    )
    CompositionLocalProvider(LocalNearbyColors provides c, LocalNearbyType provides t) {
        MaterialTheme(colorScheme = scheme, typography = typography, shapes = Shapes(
            small = Radius.badge, medium = Radius.button, large = Radius.card, extraLarge = Radius.cardLarge,
        ), content = content)
    }
}
