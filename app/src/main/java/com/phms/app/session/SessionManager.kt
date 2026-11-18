package com.phms.app.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class SessionManager(private val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val activeUser = MutableStateFlow<Long?>(null)
    val currentUserId = activeUser.asStateFlow()
    private val deadline = MutableStateFlow<Long?>(null)
    val expiresAt = deadline.asStateFlow()

    @Synchronized
    fun login(userId: Long) {
        deadline.value = elapsedMillis() + IDLE_TIMEOUT_MILLIS
        activeUser.value = userId
    }

    @Synchronized
    fun logout() {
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

    private companion object {
        const val IDLE_TIMEOUT_MILLIS = 10 * 60 * 1000L
    }
}
