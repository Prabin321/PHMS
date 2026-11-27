package com.phms.app.monitoring

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.phms.app.ui.theme.PHMSTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The Alerts screen's notification card in each device state (Phase 2C). */
class AlertNotificationCardTest {
    @get:Rule val compose = createComposeRule()

    private var availability by mutableStateOf(NotificationAvailability.PERMISSION_DENIED)
    private var denied by mutableStateOf(false)
    private var requests = 0
    private var settings = 0

    private fun has(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun show() = compose.setContent {
        PHMSTheme { AlertNotificationCard(availability, denied, onTurnOn = { requests++ }, onOpenSettings = { settings++ }) }
    }

    @Test
    fun theRuntimeRequestIsOfferedOnlyBehindAButtonAndADenialLeadsToSettings() {
        show()
        assertTrue(has(NOTIFICATIONS_OFFER) && has(NOTIFICATIONS_BEST_EFFORT))
        assertEquals(0, requests) // Nothing is requested until the user taps.
        compose.onNodeWithText(TURN_ON_NOTIFICATIONS).performClick()
        assertEquals(1, requests)
        denied = true // The user declined: no repeated prompting, only a way to settings.
        compose.waitForIdle()
        assertTrue(has(NOTIFICATIONS_DENIED) && !has(TURN_ON_NOTIFICATIONS))
        compose.onNodeWithText(OPEN_NOTIFICATION_SETTINGS).performClick()
        assertEquals(1, settings)
        assertEquals(1, requests)
    }

    @Test
    fun systemLevelBlocksPointToSettingsAndAvailableShowsNothing() {
        show()
        for (blocked in listOf(NotificationAvailability.APP_NOTIFICATIONS_OFF, NotificationAvailability.CHANNEL_BLOCKED)) {
            availability = blocked
            compose.waitForIdle()
            assertTrue(has(NOTIFICATIONS_SYSTEM_OFF) && !has(TURN_ON_NOTIFICATIONS))
            compose.onNodeWithText(OPEN_NOTIFICATION_SETTINGS).performClick()
        }
        assertEquals(2, settings)
        availability = NotificationAvailability.AVAILABLE
        compose.waitForIdle()
        assertTrue(!has(NOTIFICATIONS_SYSTEM_OFF) && !has(NOTIFICATIONS_BEST_EFFORT) && !has(OPEN_NOTIFICATION_SETTINGS))
    }
}
