package com.phms.app.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class SessionStamp(val userId: Long, val generation: Long)

internal class SessionManager(private val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var generation: Long = 0L
    private val activeUser = MutableStateFlow<Long?>(null)
    val currentUserId = activeUser.asStateFlow()
    private val deadline = MutableStateFlow<Long?>(null)
    val expiresAt = deadline.asStateFlow()

    @Synchronized
    fun login(userId: Long) {
        generation++
        deadline.value = elapsedMillis() + IDLE_TIMEOUT_MILLIS
        activeUser.value = userId
    }

    @Synchronized
    fun logout() {
        generation++
        activeUser.value = null
        deadline.value = null
    }

    @Synchronized
    fun recordInteraction() {
        val expires = deadline.value ?: return
        val now = elapsedMillis()
        if (now >= expires) {
            logout()
        } else {
            deadline.value = now + IDLE_TIMEOUT_MILLIS
        }
    }

    @Synchronized
    fun expireIfIdle(): Boolean {
        val expires = deadline.value ?: return false
        if (elapsedMillis() < expires) return false
        logout()
        return true
    }

    @Synchronized
    fun remainingIdleMillis(): Long? =
        deadline.value?.let { (it - elapsedMillis()).coerceAtLeast(0L) }

    @Synchronized
    fun logoutIfCurrent(stamp: SessionStamp): Boolean {
        // Expired sessions should still be terminated if they are the same
        // generation; never touch a newer login for another/same account.
        if (activeUser.value != stamp.userId || generation != stamp.generation) return false
        logout()
        return true
    }

    @Synchronized
    fun stampFor(userId: Long): SessionStamp? =
        if (activeUser.value == userId &&
            (deadline.value ?: 0L) > elapsedMillis()
        ) SessionStamp(userId, generation) else null

    @Synchronized
    fun isCurrent(stamp: SessionStamp?): Boolean =
        stamp != null &&
            activeUser.value == stamp.userId &&
            generation == stamp.generation &&
            (deadline.value ?: 0L) > elapsedMillis()

    /**
     * Runs [block] only if [stamp] is the current, unexpired session, while holding this manager's
     * lock, so no logout, login, account switch or idle expiry can take effect until [block]
     * returns. For short, non-blocking critical sections only (Designee Stage 4: the composer
     * launch). Does not extend the session. Returns whether [block] ran.
     */
    @Synchronized
    fun runIfCurrent(stamp: SessionStamp?, block: () -> Unit): Boolean {
        if (!isCurrent(stamp)) return false
        block()
        return true
    }

    private companion object {
        const val IDLE_TIMEOUT_MILLIS = 10 * 60 * 1000L
    }
}
