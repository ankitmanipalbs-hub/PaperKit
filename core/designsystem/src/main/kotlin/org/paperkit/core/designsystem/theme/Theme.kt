package org.paperkit.core.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = PaperKitColors.RoyalTeal,
    onPrimary = PaperKitColors.PureWhite,
    primaryContainer = PaperKitColors.TealContainerLight,
    onPrimaryContainer = Color(0xFF042F2E),
    secondary = Color(0xFF0284C7),
    onSecondary = PaperKitColors.PureWhite,
    secondaryContainer = PaperKitColors.CyanContainerLight,
    onSecondaryContainer = Color(0xFF0C4A6E),
    tertiary = PaperKitColors.WarmAmber,
    onTertiary = PaperKitColors.DeepOceanIndigo,
    tertiaryContainer = PaperKitColors.AmberContainerLight,
    onTertiaryContainer = Color(0xFF451A03),
    background = PaperKitColors.PaperWhite,
    onBackground = PaperKitColors.DeepOceanIndigo,
    surface = PaperKitColors.PureWhite,
    onSurface = PaperKitColors.DeepOceanIndigo,
    surfaceVariant = Color(0xFFF1F5F9),
    onSurfaceVariant = PaperKitColors.MutedTextLight,
    outline = PaperKitColors.SoftBorder,
    outlineVariant = PaperKitColors.MistGray,
    error = PaperKitColors.RoseError,
    onError = PaperKitColors.PureWhite,
)

private val DarkColors = darkColorScheme(
    primary = PaperKitColors.TealBright,
    onPrimary = Color(0xFF042F2E),
    primaryContainer = PaperKitColors.TealContainerDark,
    onPrimaryContainer = PaperKitColors.TealContainerLight,
    secondary = PaperKitColors.CyanAccent,
    onSecondary = PaperKitColors.DeepOceanIndigo,
    secondaryContainer = PaperKitColors.CyanContainerDark,
    onSecondaryContainer = PaperKitColors.CyanContainerLight,
    tertiary = PaperKitColors.WarmAmber,
    onTertiary = PaperKitColors.DeepOceanIndigo,
    tertiaryContainer = PaperKitColors.AmberContainerDark,
    onTertiaryContainer = PaperKitColors.AmberContainerLight,
    background = PaperKitColors.DeepOceanIndigo,
    onBackground = PaperKitColors.PaperWhite,
    surface = PaperKitColors.MidnightSlate,
    onSurface = PaperKitColors.PaperWhite,
    surfaceVariant = Color(0xFF273449),
    onSurfaceVariant = PaperKitColors.MutedTextDark,
    outline = Color(0xFF475569),
    outlineVariant = PaperKitColors.SlateSurface,
    error = PaperKitColors.RoseErrorDark,
    onError = Color(0xFF4C0519),
)

@Composable
fun PaperKitTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = PaperKitTypography,
        shapes = PaperKitShapes,
        content = content,
    )
}
