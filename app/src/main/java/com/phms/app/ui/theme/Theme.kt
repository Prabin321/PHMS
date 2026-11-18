package com.phms.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF8AD8CC),
    onPrimary = Color(0xFF063731),
    surface = Color(0xFF101F25),
    onSurface = Color(0xFFEAF5F4),
    onSurfaceVariant = Color(0xFFB7CDCD)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF07645B),
    onPrimary = Color.White,
    surface = Color(0xFFF6FBFB),
    onSurface = Color(0xFF142C35),
    onSurfaceVariant = Color(0xFF425B63)
)

@Composable
fun PHMSTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Dynamic color is available on Android 12+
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
        content = content
    )
}