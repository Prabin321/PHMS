package com.phms.app.monitoring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

/** Pure Phase 2C rules: notification availability and per-delivery notification ids. */
class OwnerNotificationRulesTest {
    private val t0 = 1_795_000_000_000L

    private fun of(sdk: Int, permission: Boolean, app: Boolean, importance: Int?) = NotificationAvailability.from(sdk, permission, app, importance)

    @Test
    fun availabilityNamesWhatTheUserMustChange() {
        assertEquals(NotificationAvailability.AVAILABLE, of(37, true, true, 3))
        assertEquals(NotificationAvailability.AVAILABLE, of(37, true, true, null)) // Channel not created yet.
        assertEquals(NotificationAvailability.PERMISSION_DENIED, of(33, false, false, 3)) // Permission is reported first.
        assertEquals(NotificationAvailability.APP_NOTIFICATIONS_OFF, of(37, true, false, 3))
        assertEquals(NotificationAvailability.CHANNEL_BLOCKED, of(37, true, true, NotificationAvailability.IMPORTANCE_NONE))
        // Before Android 13 there is no runtime permission; only app and channel settings apply.
        assertEquals(NotificationAvailability.AVAILABLE, of(26, false, true, 3))
        assertEquals(NotificationAvailability.APP_NOTIFICATIONS_OFF, of(32, false, false, 3))
        assertEquals(NotificationAvailability.CHANNEL_BLOCKED, of(26, false, true, 0))
    }

    @Test
    fun notificationIdentityIsLosslessAndExactlyInvertible() {
        val ids = listOf(1L, 42L, Int.MAX_VALUE.toLong(), Int.MAX_VALUE.toLong() + 1, Long.MAX_VALUE)
        assertEquals(ids.size, ids.map(OwnerNotifications::tag).toSet().size) // No two deliveries share an identity.
        for (id in ids) assertEquals(id, OwnerNotifications.deliveryIdOf(OwnerNotifications.tag(id)))
        assertEquals("phms-monitoring:2147483648", OwnerNotifications.tag(Int.MAX_VALUE.toLong() + 1))
        // Anything that is not exactly a PHMS tag is ignored (never cancelled).
        for (other in listOf(null, "", "phms-monitoring", "phms-monitoring:", "phms-monitoring:0", "phms-monitoring:-1",
            "phms-monitoring:01", "phms-monitoring:1x", "phms-monitoring:99999999999999999999", "other:1")) {
            assertNull(other, OwnerNotifications.deliveryIdOf(other))
        }
        assertThrows(IllegalArgumentException::class.java) { OwnerNotifications.tag(0) }
    }

    @Test
    fun theTwentyFourHourBoundaryIsMeasuredFromDetection() {
        val t = 1_795_000_000_000L
        val day = OwnerNotificationExpiry.MAX_AGE_MILLIS
        assertEquals(86_400_000L, day)
        assertFalse(OwnerNotificationExpiry.isExpired(t - 3_600_000, t)) // 1 hour.
        assertFalse(OwnerNotificationExpiry.isExpired(t - day + 60_000, t)) // 23 h 59 min.
        assertFalse(OwnerNotificationExpiry.isExpired(t - day + 1, t))
        assertTrue(OwnerNotificationExpiry.isExpired(t - day, t)) // Exactly 24 h: expired.
        assertTrue(OwnerNotificationExpiry.isExpired(t - day - 1, t))
        assertFalse(OwnerNotificationExpiry.isExpired(t + 3_600_000, t)) // Future (clock moved back): age 0.
        assertFalse(OwnerNotificationExpiry.isExpired(Long.MAX_VALUE, 0)) // No overflow at the extremes.
        assertTrue(OwnerNotificationExpiry.isExpired(0, Long.MAX_VALUE))
        assertEquals(t - day, OwnerNotificationExpiry.cutoff(t))
        assertEquals(-day, OwnerNotificationExpiry.cutoff(0)) // Nothing is expired at time 0.
        assertThrows(IllegalArgumentException::class.java) { OwnerNotificationExpiry.isExpired(-1, t) }
    }

    @Test
    fun releaseReturnsOnlyTheCurrentUnattemptedClaimWithItsAttemptCount() {
        val policy = RetryPolicy(maxAttempts = 3)
        val event = MonitoringEvent.VitalOutOfLimit(1, 42, 0, "HEART_RATE", t0 - 1_000, t0)
        val pending = DeliveryRules.initialRecords(EventDeliveryPlan.forEvent(event, AuthorizedDesignees.none(1))).single()
        val first = DeliveryRules.claim(pending, t0, 30_000, policy) as ClaimResult.Claimed
        assertEquals(DeliveryState.Pending(0, t0 + 5), DeliveryRules.release(first.record, first.token, t0 + 5)!!.state)
        // After one real (failed) attempt, a released second claim keeps attempts = 1.
        val failed = (DeliveryRules.complete(first.record, first.token, DeliveryOutcome.RetryableFailure(FailureCode.TRANSIENT), t0, policy) as AttemptResult.Accepted).record
        val second = DeliveryRules.claim(failed, t0 + 60_000, 30_000, policy) as ClaimResult.Claimed
        assertEquals(DeliveryState.Pending(1, t0 + 60_000, FailureCode.NOTIFICATIONS_BLOCKED), DeliveryRules.release(second.record, second.token, t0 + 60_000)!!.state)
        assertNull(DeliveryRules.release(second.record, first.token, t0 + 60_000)) // An older token cannot release.
        assertNull(DeliveryRules.release(failed, second.token, t0)) // Nothing in flight.
        assertEquals(DeliveryState.Pending(0, t0), DeliveryRules.release(first.record, first.token, 0)!!.state) // Never before the claim.
    }

    @Test
    fun expiryFinalizesOnlyIdleOwnerDeliveriesWithoutAnAttempt() {
        val event = MonitoringEvent.VitalOutOfLimit(1, 42, 0, "HEART_RATE", t0 - 1_000, t0)
        val plan = EventDeliveryPlan.forEvent(event, AuthorizedDesignees.fromOwnerScopedQuery(1, setOf(5)), setOf(DeliveryChannel.DESIGNEE_SMS))
        val (owner, sms) = DeliveryRules.initialRecords(plan)
        assertEquals(DeliveryState.Skipped(0, SkipCode.EXPIRED, t0 + 9), DeliveryRules.expire(owner, t0 + 9)!!.state)
        assertNull(DeliveryRules.expire(sms, t0 + 9)) // Other channels are never expired.
        val held = (DeliveryRules.claim(owner, t0, 30_000, RetryPolicy()) as ClaimResult.Claimed).record
        assertNull(DeliveryRules.expire(held, t0 + 29_999)) // A live attempt is left alone.
        assertEquals(DeliveryState.Skipped(1, SkipCode.EXPIRED, t0 + 30_000), DeliveryRules.expire(held, t0 + 30_000)!!.state)
        assertThrows(IllegalArgumentException::class.java) { DeliveryState.Skipped(0, SkipCode.CHANNEL_UNAVAILABLE, t0) } // Only expiry may have 0.
    }

    @Test
    fun blockedAndViewedHaveTheirOwnStructuredCodes() {
        assertEquals("NOTIFICATIONS_BLOCKED", FailureCode.NOTIFICATIONS_BLOCKED.name)
        assertEquals("ALREADY_VIEWED", SkipCode.ALREADY_VIEWED.name)
        // Both are allowed on the owner channel, and a blocked post is retryable, not final.
        assertEquals(true, DeliveryOutcome.RetryableFailure(FailureCode.NOTIFICATIONS_BLOCKED).isValidFor(DeliveryChannel.LOCAL_NOTIFICATION))
        assertEquals(true, DeliveryOutcome.Skipped(SkipCode.ALREADY_VIEWED).isValidFor(DeliveryChannel.LOCAL_NOTIFICATION))
    }
}
