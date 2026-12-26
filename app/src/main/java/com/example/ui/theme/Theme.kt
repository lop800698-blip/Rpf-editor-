package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val ColorShiftLow = androidx.compose.ui.graphics.Color(0xFF141C26)

private val DarkColorScheme = darkColorScheme(
    primary = AmberPrimary,
    onPrimary = AmberOnPrimary,
    primaryContainer = AmberContainer,
    onPrimaryContainer = AmberOnContainer,
    secondary = CyanSecondary,
    onSecondary = CyanOnSecondary,
    secondaryContainer = CyanContainer,
    onSecondaryContainer = CyanOnContainer,
    tertiary = EmeraldTertiary,
    onTertiary = EmeraldOnTertiary,
    tertiaryContainer = EmeraldContainer,
    onTertiaryContainer = EmeraldOnContainer,
    background = ObsidianBg,
    onBackground = InkLight,
    surface = ObsidianSurface,
    onSurface = InkLight,
    surfaceVariant = ObsidianSurfaceVariant,
    onSurfaceVariant = InkLightMuted,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = ColorShiftLow,
    surfaceContainerHigh = ObsidianSurfaceVariant,
    surfaceContainerHighest = ObsidianSurfaceHigh,
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutlineVariant,
    error = CrimsonError,
    onError = CrimsonOnError,
    errorContainer = CrimsonContainer,
    onErrorContainer = CrimsonOnContainer
)

private val LightColorScheme = lightColorScheme(
    primary = AmberLightPrimary,
    onPrimary = AmberLightOnPrimary,
    primaryContainer = AmberLightContainer,
    onPrimaryContainer = AmberLightOnContainer,
    secondary = CyanLightSecondary,
    onSecondary = CyanLightOnSecondary,
    secondaryContainer = CyanLightContainer,
    onSecondaryContainer = CyanLightOnContainer,
    tertiary = EmeraldLightTertiary,
    onTertiary = EmeraldLightOnTertiary,
    tertiaryContainer = EmeraldLightContainer,
    onTertiaryContainer = EmeraldLightOnContainer,
    background = SlateLightBg,
    onBackground = InkDark,
    surface = SlateLightSurface,
    onSurface = InkDark,
    surfaceVariant = SlateLightSurfaceVariant,
    onSurfaceVariant = InkDarkMuted,
    surfaceContainerLowest = SlateLightSurface,
    surfaceContainerLow = SlateLightBg,
    surfaceContainer = SlateLightSurface,
    surfaceContainerHigh = SlateLightSurfaceVariant,
    surfaceContainerHighest = SlateLightSurfaceHigh,
    outline = SlateLightOutline,
    outlineVariant = SlateLightOutlineVariant,
    error = CrimsonLightError,
    onError = CrimsonLightOnError,
    errorContainer = CrimsonLightContainer,
    onErrorContainer = CrimsonLightOnContainer
)

val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun RpfEditorTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = AppShapes,
        content = content
    )
}
