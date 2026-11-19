package com.phms.app.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke

/**
 * Soft ambient canvas shared by all PHMS destinations, including authentication.
 * Decoration is non-interactive and does not affect user data or navigation.
 */
@Composable
fun PhmsBackdrop(content: @Composable BoxScope.() -> Unit) {
    val dark = isSystemInDarkTheme()
    val top = if (dark) Color(0xFF102F39) else Color(0xFFD5F3EC)
    val bottom = if (dark) Color(0xFF0A1729) else Color(0xFFEAF1FF)
    val accent = if (dark) Color(0xFF59C9BD) else Color(0xFF3AA99D)
    val other = if (dark) Color(0xFF6386D7) else Color(0xFF8CA8E7)
    Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(top, bottom)))
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val scale = size.minDimension
            drawCircle(
                color = accent.copy(alpha = if (dark) 0.08f else 0.12f),
                radius = scale * 0.68f,
                center = Offset(size.width * 1.02f, size.height * 0.05f)
            )
            drawCircle(
                color = other.copy(alpha = if (dark) 0.10f else 0.11f),
                radius = scale * 0.55f,
                center = Offset(-scale * 0.30f, size.height * 0.85f)
            )
            drawCircle(
                color = accent.copy(alpha = 0.11f),
                radius = scale * 0.22f,
                center = Offset(size.width * 0.88f, size.height * 0.76f),
                style = Stroke(width = 2f)
            )
        }
        content()
    }
}
