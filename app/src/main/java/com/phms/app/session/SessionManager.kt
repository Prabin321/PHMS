package com.phms.app.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class SessionManager {
    private val activeUser = MutableStateFlow<Long?>(null)
    val currentUserId = activeUser.asStateFlow()

    fun login(userId: Long) {
        activeUser.value = userId
    }

    fun logout() {
        activeUser.value = null
    }
}
