package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val OurSafeLightColors = lightColorScheme(
    primary = DeepForestGreen,
    onPrimary = WarmCreamSurface,
    primaryContainer = SoftLinenContainer,
    onPrimaryContainer = CharcoalInk,
    secondary = TrustEmerald,
    onSecondary = WarmCreamSurface,
    secondaryContainer = WarmSandSubtle,
    onSecondaryContainer = CharcoalInk,
    tertiary = SoftSageLeaf,
    onTertiary = WarmCreamSurface,
    background = AlabasterBackground,
    onBackground = CharcoalInk,
    surface = WarmCreamSurface,
    onSurface = CharcoalInk,
    surfaceVariant = SoftLinenContainer,
    onSurfaceVariant = MutedWarmSlate,
    outline = StoneBorder,
    outlineVariant = WarmSandSubtle,
    error = DestructiveTerracotta,
    onError = WarmCreamSurface,
    errorContainer = DestructiveSoftTint,
    onErrorContainer = DestructiveTerracotta
)

private val OurSafeDarkColors = darkColorScheme(
    primary = LightForestAccent,
    onPrimary = DarkPineBackground,
    primaryContainer = DarkLinenContainer,
    onPrimaryContainer = WarmIvoryText,
    secondary = LightForestAccent,
    onSecondary = DarkPineBackground,
    secondaryContainer = DarkLinenContainer,
    onSecondaryContainer = WarmIvoryText,
    tertiary = SoftSageLeaf,
    onTertiary = DarkPineBackground,
    background = DarkPineBackground,
    onBackground = WarmIvoryText,
    surface = DarkPineSurface,
    onSurface = WarmIvoryText,
    surfaceVariant = DarkLinenContainer,
    onSurfaceVariant = WarmMistSecondary,
    outline = DarkStoneBorder,
    outlineVariant = DarkLinenContainer,
    error = LightTerracotta,
    onError = DarkPineBackground,
    errorContainer = DarkDestructiveTint,
    onErrorContainer = LightTerracotta
)

@Immutable
data class OurSafeExtendedColors(
    val trustGreen: Color,
    val primaryPillBg: Color,
    val primaryPillText: Color,
    val subtleCardBg: Color,
    val botanicalTint: Color,
    val isDark: Boolean
)

val LocalOurSafeColors = staticCompositionLocalOf {
    OurSafeExtendedColors(
        trustGreen = TrustEmerald,
        primaryPillBg = CharcoalInk,
        primaryPillText = WarmCreamSurface,
        subtleCardBg = SoftLinenContainer,
        botanicalTint = SoftSageLeaf,
        isDark = false
    )
}

val OurSafeShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun OurSafeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) OurSafeDarkColors else OurSafeLightColors
    val extended = if (darkTheme) {
        OurSafeExtendedColors(
            trustGreen = LightForestAccent,
            primaryPillBg = WarmIvoryText,
            primaryPillText = DarkPineBackground,
            subtleCardBg = DarkLinenContainer,
            botanicalTint = SoftSageLeaf.copy(alpha = 0.55f),
            isDark = true
        )
    } else {
        OurSafeExtendedColors(
            trustGreen = TrustEmerald,
            primaryPillBg = CharcoalInk,
            primaryPillText = WarmCreamSurface,
            subtleCardBg = SoftLinenContainer,
            botanicalTint = SoftSageLeaf,
            isDark = false
        )
    }

    CompositionLocalProvider(LocalOurSafeColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = OurSafeTypography,
            shapes = OurSafeShapes,
            content = content
        )
    }
}
