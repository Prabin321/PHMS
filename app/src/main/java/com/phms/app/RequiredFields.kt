package com.phms.app

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun Modifier.requiredField(): Modifier = semantics { stateDescription = "Required" }

internal class FormFieldTarget {
    private val focus = FocusRequester()
    private val scroll = BringIntoViewRequester()

    fun modifier(): Modifier = Modifier.bringIntoViewRequester(scroll).focusRequester(focus)

    fun reveal(scope: CoroutineScope) {
        scope.launch {
            withFrameNanos { }
            focus.requestFocus()
            scroll.bringIntoView()
        }
    }
}

@Composable
internal fun RequiredFieldsNote() {
    Text(
        "* Required fields",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
internal fun RequiredFieldsError() {
    Text(
        "Please complete all required (*) fields.",
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error
    )
}
