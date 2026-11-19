package com.phms.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// Shared visual identity for all PHMS screens. Avoid page-specific white defaults.
private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF82DDD0),
    onPrimary = Color(0xFF003A35),
    primaryContainer = Color(0xFF175A56),
    onPrimaryContainer = Color(0xFFD5FFF7),
    secondary = Color(0xFFB4CBFF),
    onSecondary = Color(0xFF132C5D),
    secondaryContainer = Color(0xFF293F6B),
    onSecondaryContainer = Color(0xFFDFE8FF),
    tertiary = Color(0xFFFFC5A9),
    onTertiary = Color(0xFF552B1B),
    tertiaryContainer = Color(0xFF59382F),
    onTertiaryContainer = Color(0xFFFFE5DB),
    background = Color(0xFF091920),
    onBackground = Color(0xFFEAF7F7),
    surface = Color(0xFF14272E),
    onSurface = Color(0xFFEAF7F7),
    surfaceVariant = Color(0xFF263F47),
    onSurfaceVariant = Color(0xFFC1D8D9),
    outline = Color(0xFF6B9096)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF056E67),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFBDEFE5),
    onPrimaryContainer = Color(0xFF0A4743),
    secondary = Color(0xFF395C9B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE7FF),
    onSecondaryContainer = Color(0xFF173560),
    tertiary = Color(0xFF9B553A),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE1D3),
    onTertiaryContainer = Color(0xFF5A2A20),
    background = Color(0xFFE8F5F4),
    onBackground = Color(0xFF17313A),
    surface = Color(0xFFF4FBFA),
    onSurface = Color(0xFF17313A),
    surfaceVariant = Color(0xFFD9EBEA),
    onSurfaceVariant = Color(0xFF48636B),
    outline = Color(0xFF769A9F)
)

@Composable
fun PHMSTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp),
            small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp),
            extraLarge = RoundedCornerShape(28.dp)
        ),
        content = content
    )
}
