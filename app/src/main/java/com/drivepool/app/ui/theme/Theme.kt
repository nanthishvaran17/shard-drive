package com.drivepool.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColors = lightColorScheme(
    primary = Color(0xFF0C66E4),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE9F2FF),
    onPrimaryContainer = Color(0xFF0055CC),
    secondary = Color(0xFF0C831F), // Blinkit-inspired crisp emerald green
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6F6EA),
    onSecondaryContainer = Color(0xFF0A6618),
    tertiary = Color(0xFF6554C0),
    tertiaryContainer = Color(0xFFF3F0FF),
    onTertiaryContainer = Color(0xFF403294),
    error = Color(0xFFE23744), // Zomato-inspired crisp coral red
    onError = Color.White,
    errorContainer = Color(0xFFFDEBED),
    onErrorContainer = Color(0xFFB31B27),
    background = Color(0xFFF4F5F7), // Soft neutral consumer-app canvas
    onBackground = Color(0xFF1C1E21),
    surface = Color.White,
    onSurface = Color(0xFF1C1E21),
    surfaceVariant = Color(0xFFEDF0F4),
    onSurfaceVariant = Color(0xFF686B78), // Crisp slate gray subtitle ink
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF7F8FA),
    surfaceContainerHigh = Color(0xFFEDF0F4),
    outline = Color(0xFFD5D9E0),
    outlineVariant = Color(0xFFE8EBEF)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF6BA6FF),
    onPrimary = Color(0xFF002B6B),
    primaryContainer = Color(0xFF0C3B82),
    onPrimaryContainer = Color(0xFFD6E6FF),
    secondary = Color(0xFF57C96B),
    onSecondary = Color(0xFF06380E),
    secondaryContainer = Color(0xFF114D1B),
    onSecondaryContainer = Color(0xFFC8F5D0),
    tertiary = Color(0xFFB8A9FF),
    tertiaryContainer = Color(0xFF332673),
    onTertiaryContainer = Color(0xFFEAE5FF),
    error = Color(0xFFFF6B76),
    errorContainer = Color(0xFF69141C),
    onErrorContainer = Color(0xFFFFDADE),
    background = Color(0xFF0F1115),
    onBackground = Color(0xFFF3F4F6),
    surface = Color(0xFF181B21),
    onSurface = Color(0xFFF3F4F6),
    surfaceVariant = Color(0xFF232730),
    onSurfaceVariant = Color(0xFFA7ADBA),
    surfaceContainerLowest = Color(0xFF14171C),
    surfaceContainerLow = Color(0xFF181B21),
    surfaceContainer = Color(0xFF1E222A),
    surfaceContainerHigh = Color(0xFF252A34),
    outline = Color(0xFF3A4150),
    outlineVariant = Color(0xFF2B303B)
)

private val DrivePoolShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp)
)

@Composable
fun DrivePoolTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = DrivePoolTypography,
        shapes = DrivePoolShapes,
        content = content
    )
}
