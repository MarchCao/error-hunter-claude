package top.haice.errorhunter.claude.ui.theme

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private fun c(rgb: Int) = Color(0xFF000000.toInt() or rgb)

/** 永远是浅色方案：不跟随系统暗色，避免灰底紫字（V0.2 已发现的问题）。 */
val EhColors = lightColorScheme(
    primary = c(Palette.BRAND),
    onPrimary = c(Palette.ON_BRAND),
    primaryContainer = c(Palette.BRAND_CONTAINER),
    onPrimaryContainer = c(Palette.ON_BRAND_CONTAINER),
    secondary = c(Palette.BRAND),
    onSecondary = c(Palette.ON_BRAND),
    secondaryContainer = c(Palette.BRAND_CONTAINER),
    onSecondaryContainer = c(Palette.ON_BRAND_CONTAINER),
    tertiary = c(Palette.ACCENT_TEXT),
    onTertiary = c(Palette.CARD),
    tertiaryContainer = c(Palette.ACCENT_CONTAINER),
    onTertiaryContainer = c(Palette.ACCENT_TEXT),
    background = c(Palette.BACKGROUND),
    onBackground = c(Palette.TEXT),
    surface = c(Palette.CARD),
    onSurface = c(Palette.TEXT),
    surfaceVariant = c(Palette.BACKGROUND),
    onSurfaceVariant = c(Palette.TEXT_SECONDARY),
    surfaceTint = c(Palette.BRAND),
    surfaceContainerLowest = c(Palette.CARD),
    surfaceContainerLow = c(Palette.CARD),
    surfaceContainer = c(Palette.CARD),
    surfaceContainerHigh = c(Palette.CARD),
    surfaceContainerHighest = c(Palette.BACKGROUND),
    error = c(Palette.ERROR),
    onError = c(Palette.ON_BRAND),
    errorContainer = c(Palette.ERROR_CONTAINER),
    onErrorContainer = c(Palette.ON_ERROR_CONTAINER),
    outline = c(Palette.TEXT_SECONDARY),
    outlineVariant = c(Palette.BORDER),
)

/** 标题24 / 模块18 / 正文16 / 辅助13（sp）。 */
val EhTypography = Typography(
    headlineMedium = TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    labelSmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
)

/**
 * 根主题：MaterialTheme + 明确背景的 Surface（同时设置 contentColor）。
 * 所有页面都放在它里面，保证任何文字都有明确的前景/背景。
 */
@Composable
fun ErrorHunterTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = EhColors, typography = EhTypography) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            content = content,
        )
    }
}
