package com.phms.app

import com.phms.app.session.SessionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionManagerTest {
    private var now = 1_000L
    private val session = SessionManager { now }

    @Test
    fun expiresAtTenMinutesExactlyEvenWithoutForegroundChecks() {
        session.login(7)
        now += 599_999L
        assertFalse(session.expireIfIdle())
        assertEquals(7L, session.currentUserId.value)
        assertEquals(1L, session.remainingIdleMillis())

        now += 1L
        assertTrue(session.expireIfIdle())
        assertNull(session.currentUserId.value)
        assertNull(session.expiresAt.value)
    }

    @Test
    fun interactionExtendsDeadlineButCannotReviveAnExpiredSession() {
        session.login(7)
        now += 590_000L
        session.recordInteraction()
        now += 10_000L
        assertFalse(session.expireIfIdle())
        assertEquals(590_000L, session.remainingIdleMillis())

        now += 590_000L
        session.recordInteraction()
        assertNull(session.currentUserId.value)
        assertNull(session.remainingIdleMillis())
    }

    @Test
    fun logoutClearsOwnerAndDeadlineBeforeAnotherAccountStarts() {
        session.login(7)
        val oldDeadline = session.expiresAt.value
        session.logout()
        session.recordInteraction()
        assertNull(session.currentUserId.value)
        assertNull(session.expiresAt.value)

        now += 500_000L
        session.login(12)
        now = checkNotNull(oldDeadline)
        assertFalse(session.expireIfIdle())
        assertEquals(12L, session.currentUserId.value)
        assertEquals(500_000L, session.remainingIdleMillis())
    }

    @Test
    fun staleSessionStampCannotWriteAfterLogoutOrSameUserRelogin() {
        session.login(7)
        val old = session.stampFor(7L)
        assertTrue(session.isCurrent(old))
        session.logout()
        assertFalse(session.isCurrent(old))
        session.login(7)
        assertFalse(session.isCurrent(old))
        assertTrue(session.isCurrent(session.stampFor(7L)))
    }

    @Test
    fun sessionStampExpiresWithoutExplicitLogoutAndRejectsOtherAccount() {
        session.login(7)
        val old = session.stampFor(7L)
        assertNull(session.stampFor(12L))
        now += 600_000L
        assertFalse(session.isCurrent(old))
        assertNull(session.stampFor(7L))
    }

    @Test
    fun conditionalLogoutOnlyTerminatesTheOriginalSession() {
        session.login(7)
        val original = checkNotNull(session.stampFor(7L))
        session.logout()
        session.login(12)
        assertFalse(session.logoutIfCurrent(original))
        assertEquals(12L, session.currentUserId.value)
        val current = checkNotNull(session.stampFor(12L))
        assertTrue(session.logoutIfCurrent(current))
        assertNull(session.currentUserId.value)
    }

    @Test
    fun conditionalLogoutClosesSameExpiredGeneration() {
        session.login(7)
        val stamp = checkNotNull(session.stampFor(7L))
        now += 600_000L
        assertTrue(session.logoutIfCurrent(stamp))
        assertNull(session.currentUserId.value)
    }

    @Test
    fun newProcessStartsWithoutAnAuthenticatedOwner() {
        session.login(7)
        val restarted = SessionManager { now }
        assertNull(restarted.currentUserId.value)
        assertNull(restarted.expiresAt.value)
    }
}
