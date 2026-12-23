package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val HoloColorScheme = darkColorScheme(
    primary = HoloCyan,
    onPrimary = HoloOnCyan,
    primaryContainer = HoloCyanContainer,
    onPrimaryContainer = HoloCyan,
    secondary = HoloIndigo,
    onSecondary = HoloBgDeep,
    secondaryContainer = HoloIndigoContainer,
    onSecondaryContainer = HoloIce,
    tertiary = HoloEmerald,
    onTertiary = HoloBgDeep,
    tertiaryContainer = HoloEmeraldContainer,
    onTertiaryContainer = HoloEmerald,
    background = HoloBgDeep,
    onBackground = HoloIce,
    surface = HoloBgSurface,
    onSurface = HoloIce,
    surfaceVariant = HoloSurfaceVariant,
    onSurfaceVariant = HoloSlate,
    surfaceContainerLowest = HoloBgDeep,
    surfaceContainerLow = HoloBgSurface,
    surfaceContainer = HoloSurfaceVariant,
    surfaceContainerHigh = HoloSurfaceHigh,
    outline = HoloOutline,
    outlineVariant = HoloOutlineSubtle,
    error = HoloRose,
    onError = HoloOnRose,
    errorContainer = HoloRoseContainer,
    onErrorContainer = HoloIce,
    scrim = HoloScrim
)

val HoloShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun HoloCallTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = HoloColorScheme,
        typography = HoloTypography,
        shapes = HoloShapes,
        content = content
    )
}
