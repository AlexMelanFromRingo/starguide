package starguide.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val LocalNightColors = staticCompositionLocalOf { NightColors.Night }

private val baseTypography = Typography()

private val AppTypography = Typography(
    displaySmall = baseTypography.displaySmall.copy(fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 36.sp, fontFeatureSettings = "tnum"),
    headlineSmall = baseTypography.headlineSmall.copy(fontWeight = FontWeight.Bold, fontSize = 24.sp),
    titleLarge = baseTypography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 20.sp),
    titleMedium = baseTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    titleSmall = baseTypography.titleSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
    bodyLarge = baseTypography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = baseTypography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = baseTypography.labelMedium.copy(fontSize = 13.sp),
)

/** Большие табличные цифры для времени и выдержки. */
val BigNumber = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, lineHeight = 36.sp, fontFeatureSettings = "tnum")
val HugeNumber = TextStyle(fontSize = 44.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 46.sp, fontFeatureSettings = "tnum")

@Composable
fun StarGuideTheme(red: Boolean, content: @Composable () -> Unit) {
    val c = if (red) NightColors.Red else NightColors.Night
    val scheme = darkColorScheme(
        primary = c.accent, onPrimary = c.onAccent, primaryContainer = c.panel, onPrimaryContainer = c.ink,
        secondary = c.accent, onSecondary = c.onAccent, secondaryContainer = c.line, onSecondaryContainer = c.ink,
        tertiary = c.good, onTertiary = c.bg,
        background = c.bg, onBackground = c.ink, surface = c.bg, onSurface = c.ink,
        surfaceVariant = c.panel, onSurfaceVariant = c.dim, surfaceContainer = c.panel, surfaceContainerHigh = c.panel,
        surfaceContainerHighest = c.line, surfaceContainerLow = c.bg, surfaceContainerLowest = c.bg,
        outline = c.line, outlineVariant = c.line, error = c.bad, onError = c.bg, inverseSurface = c.ink, inverseOnSurface = c.bg,
        scrim = androidx.compose.ui.graphics.Color.Black,
    )
    CompositionLocalProvider(LocalNightColors provides c) {
        MaterialTheme(colorScheme = scheme, typography = AppTypography, content = content)
    }
}
