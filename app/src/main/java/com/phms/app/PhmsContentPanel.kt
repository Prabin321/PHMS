package com.phms.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Shared content surface for forms and maintenance pages.
 * External page gutters are applied before this modifier, internal padding afterward.
 */
@Composable
internal fun Modifier.phmsContentPanel(): Modifier {
    val shape = RoundedCornerShape(24.dp)
    return this
        .shadow(elevation = 3.dp, shape = shape, clip = false)
        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f), shape)
        .border(
            1.dp,
            MaterialTheme.colorScheme.outline.copy(alpha = 0.19f),
            shape
        )
}
