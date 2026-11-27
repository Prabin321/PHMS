package com.phms.app.monitoring

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal const val NO_ALERTS = "No alerts"

/**
 * Stateless list for the future Alerts screen (Phase 2A). **Not connected** to Room, the session
 * or navigation: the Phase 2 screen will pass items built by [AlertPresentation] from
 * `SessionDisplay.displayed()` and persist [onMarkSeen] / [onDismiss] through owner-scoped
 * writes. Items are shown in the order given (newest first from [AlertListRules]). Each action's
 * accessibility label names that alert's reason and time, so cards with the same title are
 * distinguishable.
 */
@Composable
internal fun AlertsList(
    items: List<AlertListItem>,
    onMarkSeen: (Long) -> Unit,
    onDismiss: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (items.isEmpty()) {
            item { Text(NO_ALERTS, style = MaterialTheme.typography.bodyLarge) }
        }
        items(items, key = { it.alertId }) { item -> AlertCard(item, onMarkSeen, onDismiss) }
    }
}

@Composable
private fun AlertCard(item: AlertListItem, onMarkSeen: (Long) -> Unit, onDismiss: (Long) -> Unit) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().semantics { stateDescription = item.stateDescription },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = when {
                item.dismissed -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                item.unread -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                else -> MaterialTheme.colorScheme.surface
            }
        )
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Status is written out, not shown by colour alone.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(item.stateDescription, style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (item.unread) FontWeight.Bold else FontWeight.Normal)
                if (item.urgent) Text("Urgent", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
            }
            Text(item.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                fontWeight = if (item.unread) FontWeight.Bold else FontWeight.Normal)
            Text(item.reason, style = MaterialTheme.typography.bodyMedium)
            Text(item.timeText, style = MaterialTheme.typography.bodySmall)
            if (!item.dismissed) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (item.unread) {
                        OutlinedButton(
                            onClick = { onMarkSeen(item.alertId) },
                            modifier = Modifier.semantics { contentDescription = "Mark as seen: ${item.reason} ${item.timeText}" }
                        ) { Text("Mark as seen") }
                    }
                    TextButton(
                        onClick = { onDismiss(item.alertId) },
                        modifier = Modifier.semantics { contentDescription = "Dismiss: ${item.reason} ${item.timeText}" }
                    ) { Text("Dismiss") }
                }
            }
        }
    }
}
