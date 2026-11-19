package com.phms.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Subtle pointer/keyboard lift for cards. Works with mouse or trackpad hover
 * and accessibility/keyboard focus; touch still uses the card's normal ripple.
 * Transform only: no layout reflow or shifting adjacent elements.
 */
internal fun Modifier.phmsHoverLift(): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused = remember { mutableStateOf(false) }
    val lift by animateFloatAsState(
        targetValue = if (hovered || focused.value) 1f else 0f,
        animationSpec = tween(durationMillis = 170),
        label = "Card lift"
    )
    this
        .hoverable(interaction)
        .onFocusChanged { focused.value = it.isFocused }
        .graphicsLayer {
            scaleX = 1f + 0.018f * lift
            scaleY = 1f + 0.018f * lift
            translationY = -5f * density * lift
        }
}
