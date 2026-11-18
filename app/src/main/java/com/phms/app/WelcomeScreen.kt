package com.phms.app

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun WelcomeScreen(onLogin: () -> Unit, onRegister: () -> Unit) {
    val dark = isSystemInDarkTheme()
    val gradient = if (dark) {
        listOf(Color(0xFF102D31), Color(0xFF152840))
    } else {
        listOf(Color(0xFFDCF6F0), Color(0xFFE2EEFD))
    }
    // Compose animations use the system animator duration scale.
    val motion by rememberInfiniteTransition(label = "Welcome motion").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(4600), RepeatMode.Reverse),
        label = "Gentle float"
    )
    val accent = MaterialTheme.colorScheme.primary

    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(gradient))) {
        Canvas(Modifier.matchParentSize()) {
            drawCircle(accent.copy(alpha = 0.09f), size.width * 0.33f,
                Offset(size.width * 0.9f, size.height * (0.17f + motion * 0.045f)))
            drawCircle(accent.copy(alpha = 0.08f), size.width * 0.42f,
                Offset(size.width * 0.04f, size.height * (0.83f - motion * 0.05f)))
        }
        Column(
            modifier = Modifier.align(Alignment.Center).widthIn(max = 440.dp)
                .fillMaxWidth().verticalScroll(rememberScrollState()).padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            HeartMascot { motion }
            Text("Welcome to PHMS", style = MaterialTheme.typography.headlineLarge,
                textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface)
            Text("Personal Health Monitoring System", textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onLogin, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Text("Login")
            }
            OutlinedButton(onClick = onRegister, modifier = Modifier.fillMaxWidth()) {
                Text("Create Account")
            }
        }
    }
}

@Composable
private fun HeartMascot(motion: () -> Float) {
    Canvas(Modifier.size(132.dp)) {
        val w = size.width
        val h = size.height
        val y = -motion() * h * 0.045f
        drawCircle(Color(0xFFD0EEE9), radius = w * 0.47f, center = center)
        val heart = Path().apply {
            moveTo(w * 0.5f, h * 0.82f + y)
            cubicTo(w * 0.39f, h * 0.72f + y, w * 0.18f, h * 0.57f + y, w * 0.18f, h * 0.40f + y)
            cubicTo(w * 0.18f, h * 0.21f + y, w * 0.40f, h * 0.18f + y, w * 0.5f, h * 0.33f + y)
            cubicTo(w * 0.60f, h * 0.18f + y, w * 0.82f, h * 0.21f + y, w * 0.82f, h * 0.40f + y)
            cubicTo(w * 0.82f, h * 0.57f + y, w * 0.61f, h * 0.72f + y, w * 0.5f, h * 0.82f + y)
            close()
        }
        drawPath(heart, Color(0xFF087A6F))
        drawCircle(Color.White, w * 0.027f, Offset(w * 0.39f, h * 0.46f + y))
        drawCircle(Color.White, w * 0.027f, Offset(w * 0.61f, h * 0.46f + y))
        drawArc(Color.White, 15f, 150f, false, Offset(w * 0.43f, h * 0.48f + y),
            Size(w * 0.14f, h * 0.11f), style = Stroke(width = 2.5.dp.toPx()))
    }
}
