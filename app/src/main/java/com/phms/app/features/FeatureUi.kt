package com.phms.app.features

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun FeaturePage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 16.dp)
            .background(
                MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                MaterialTheme.shapes.large
            )
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content
    )
}

@Composable
internal fun Heading(value: String) = Text(value, style = MaterialTheme.typography.headlineSmall)

@Composable
internal fun Field(label: String, value: String, multiline: Boolean = false, change: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = change, label = { Text(label) },
        modifier = Modifier.fillMaxWidth(), singleLine = !multiline,
        minLines = if (multiline) 2 else 1
    )
}

@Composable
internal fun <T> Choice(label: String, selected: T, options: List<T>, display: (T) -> String, select: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(label)
        OutlinedButton(onClick = { open = true }) { Text(display(selected)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(display(option)) }, onClick = {
                    open = false
                    select(option)
                })
            }
        }
    }
}

@Composable
internal fun FormButtons(label: String, busy: Boolean, save: () -> Unit, cancel: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.Button(onClick = save, enabled = !busy) { Text(label) }
        OutlinedButton(onClick = cancel, enabled = !busy) { Text("Cancel") }
    }
}

internal class ScreenTask(private val launchOnScreen: (suspend () -> Unit) -> Unit) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set

    fun <T> run(work: suspend () -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true
        error = ""
        launchOnScreen {
            try {
                done(withContext(Dispatchers.IO) { work() })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IllegalStateException) {
                error = "Your session ended or the record is no longer available. Please sign in again."
            } catch (failure: android.database.SQLException) {
                error = "Could not read or save the records. Please try again."
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberScreenTask(): ScreenTask {
    val scope = rememberCoroutineScope()
    return remember(scope) { ScreenTask { action -> scope.launch { action() } } }
}
