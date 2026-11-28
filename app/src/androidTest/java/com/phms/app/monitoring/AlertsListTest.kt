package com.phms.app.monitoring

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.phms.app.ui.theme.PHMSTheme
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Standalone Alerts list with in-memory records only; not connected to Room or navigation. */
class AlertsListTest {
    @get:Rule val compose = createComposeRule()

    private val t = 1_795_000_000_000L
    private val owner = 1L

    private var records by mutableStateOf(
        listOf(
            AlertRecord(1, MonitoringEvent.VitalOutOfLimit(owner, 11, 0, "HEART_RATE", t - 60_000, t)),
            AlertRecord(2, MonitoringEvent.VitalOutOfLimit(owner, 12, 0, "GLUCOSE", t - 30_000, t + 1_000), AlertReadState.Seen(t + 2_000)),
            AlertRecord(3, MonitoringEvent.VitalOutOfLimit(2, 13, 0, "CHOLESTEROL", t, t + 5_000)) // Another account.
        )
    )

    private fun show() {
        compose.setContent {
            PHMSTheme {
                AlertsList(
                    items = AlertPresentation.list(owner, records, ZoneOffset.UTC),
                    onMarkSeen = { id -> update(id) { AlertReadRules.markSeen(it, owner, t + 10_000).record } },
                    onDismiss = { id -> update(id) { AlertReadRules.dismiss(it, owner, t + 20_000).record } }
                )
            }
        }
    }

    private fun update(id: Long, change: (AlertRecord) -> AlertRecord) {
        records = records.map { if (it.alertId == id) change(it) else it }
    }

    private fun state(description: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, description)

    @Test
    fun listsTheOwnersAlertsNewestFirstWithReadState() {
        show()
        val titles = compose.onAllNodes(hasText("A Glucose level reading was outside your limits.") or
            hasText("A Heart rate reading was outside your limits.")).fetchSemanticsNodes()
            .map { it.config[SemanticsProperties.Text].joinToString() }
        assertEquals(listOf("A Glucose level reading was outside your limits.", "A Heart rate reading was outside your limits."), titles)
        compose.onAllNodes(hasText("A Cholesterol reading was outside your limits.")).assertCountEquals(0) // Other account.
        compose.onNode(state("Unread")).assertExists()
        compose.onNode(state("Seen")).assertExists()
        compose.onNodeWithText("Reading time: 2026-11-18 11:05").assertExists()
        compose.onNodeWithText("Reading time: 2026-11-18 11:06").assertExists()
    }

    @Test
    fun markingSeenAndDismissingChangeOnlyTheSelectedAlert() {
        show()
        val heartRate = "A Heart rate reading was outside your limits. Reading time: 2026-11-18 11:05"
        val glucose = "A Glucose level reading was outside your limits. Reading time: 2026-11-18 11:06"
        val glucoseBefore = records.single { it.alertId == 2L }

        compose.onNode(hasContentDescription("Mark as seen: $heartRate")).performClick()
        compose.waitForIdle()
        assertEquals(AlertReadState.Seen(t + 10_000), records.single { it.alertId == 1L }.readState)
        assertEquals(glucoseBefore, records.single { it.alertId == 2L }) // Untouched.
        compose.onAllNodes(state("Unread")).assertCountEquals(0)

        // Dismiss the glucose card specifically (both cards have the same title).
        compose.onNode(hasContentDescription("Dismiss: $glucose")).performClick()
        compose.waitForIdle()
        assertEquals(AlertReadState.Dismissed(t + 2_000, t + 20_000), records.single { it.alertId == 2L }.readState)
        assertEquals(AlertReadState.Seen(t + 10_000), records.single { it.alertId == 1L }.readState) // Untouched.
        assertEquals(listOf(3L), records.filter { it.ownerId != owner }.map { it.alertId }) // Other account untouched.
        assertEquals(AlertReadState.Unread, records.single { it.alertId == 3L }.readState)
        compose.onAllNodes(hasContentDescription("Dismiss: $glucose")).assertCountEquals(0) // Dismissed card left the list.
        compose.onNode(hasContentDescription("Dismiss: $heartRate")).assertExists()
    }

    @Test
    fun showsAnEmptyState() {
        records = emptyList()
        show()
        compose.onNodeWithText(NO_ALERTS).assertExists()
    }

    @Test
    fun dismissedItemsOfferNoActionsAndSayDismissed() {
        compose.setContent {
            PHMSTheme {
                AlertsList(
                    items = AlertPresentation.list(owner, listOf(
                        AlertRecord(4, MonitoringEvent.MissedDose(owner, 7, t, t), AlertReadState.Dismissed(t, t))
                    ), ZoneOffset.UTC, includeDismissed = true),
                    onMarkSeen = {}, onDismiss = {}
                )
            }
        }
        compose.onNode(state("Dismissed")).assertExists()
        compose.onNodeWithText("Dismissed").assertExists()
        compose.onAllNodes(hasText("Dismiss")).assertCountEquals(0)
        compose.onAllNodes(hasText("Mark as seen")).assertCountEquals(0)
    }
}
