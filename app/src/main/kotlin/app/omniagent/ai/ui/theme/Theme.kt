package app.omniagent.ai.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import app.omniagent.ai.data.prefs.ThemeMode

private val Dark: ColorScheme = darkColorScheme(
    primary = Color(0xFF8FA8FF), onPrimary = Color(0xFF0B1330), primaryContainer = Color(0xFF26347A), onPrimaryContainer = Color(0xFFDDE3FF),
    secondary = Color(0xFF7FD6C2), onSecondary = Color(0xFF00201A), secondaryContainer = Color(0xFF1E4A40), onSecondaryContainer = Color(0xFFBDF2E5),
    tertiary = Color(0xFFFFB86B), onTertiary = Color(0xFF2B1700),
    background = Color(0xFF0E1117), onBackground = Color(0xFFE6E8EE),
    surface = Color(0xFF121722), onSurface = Color(0xFFE6E8EE), surfaceVariant = Color(0xFF1B2230), onSurfaceVariant = Color(0xFFA9B1C3),
    surfaceContainer = Color(0xFF171D2A), surfaceContainerHigh = Color(0xFF1D2433), surfaceContainerHighest = Color(0xFF242C3D), surfaceContainerLow = Color(0xFF141A25),
    outline = Color(0xFF3A4458), outlineVariant = Color(0xFF2A3345),
    error = Color(0xFFFF7B7B), onError = Color(0xFF2D0000), errorContainer = Color(0xFF5A1A1A), onErrorContainer = Color(0xFFFFDAD6),
)

private val Light: ColorScheme = lightColorScheme(
    primary = Color(0xFF3B54C8), onPrimary = Color.White, primaryContainer = Color(0xFFDDE3FF), onPrimaryContainer = Color(0xFF0B1A63),
    secondary = Color(0xFF0F7B66), onSecondary = Color.White, secondaryContainer = Color(0xFFBDF2E5), onSecondaryContainer = Color(0xFF00201A),
    tertiary = Color(0xFF9A5B00), onTertiary = Color.White,
    background = Color(0xFFF7F8FB), onBackground = Color(0xFF14181F),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF14181F), surfaceVariant = Color(0xFFEBEEF5), onSurfaceVariant = Color(0xFF4A5366),
    surfaceContainer = Color(0xFFF0F2F8), surfaceContainerHigh = Color(0xFFE9ECF4), surfaceContainerHighest = Color(0xFFE2E6F0), surfaceContainerLow = Color(0xFFF4F6FA),
    outline = Color(0xFF8A93A6), outlineVariant = Color(0xFFD3D8E3),
    error = Color(0xFFBA1A1A), onError = Color.White, errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
)

private val AppTypography = Typography(
    headlineMedium = TextStyle(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(20.dp),
)

val CodeFont = FontFamily.Monospace

@Composable
fun OmniTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.DARK -> true; ThemeMode.LIGHT -> false; ThemeMode.SYSTEM -> isSystemInDarkTheme() }
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = AppTypography, shapes = AppShapes, content = content)
}

/** Syntax colors for the code editor and code blocks. */
data class SyntaxColors(val keyword: Color, val string: Color, val comment: Color, val number: Color, val type: Color, val annotation: Color, val tag: Color, val attribute: Color, val plain: Color)

fun syntaxColors(dark: Boolean) = if (dark) SyntaxColors(
    Color(0xFFC792EA), Color(0xFFA5E075), Color(0xFF6B7487), Color(0xFFF2A466), Color(0xFF7FDBFF), Color(0xFFFFCB6B), Color(0xFFFF7B8B), Color(0xFF82AAFF), Color(0xFFE6E8EE),
) else SyntaxColors(
    Color(0xFF7B3FB5), Color(0xFF2E7D32), Color(0xFF7A8294), Color(0xFFB45309), Color(0xFF00698F), Color(0xFF9A6700), Color(0xFFC0304A), Color(0xFF2F55C0), Color(0xFF14181F),
)
