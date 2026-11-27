package com.phms.app.session

import com.phms.app.LoginViewModel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One interactive login session, captured when a signed-in screen is created.
 *
 * Built only from the existing single [SessionManager] (the one owned by [LoginViewModel]); it
 * never creates a session of its own. Authorization is tied to the [SessionStamp] taken at
 * creation, so the binding is permanently invalid after logout, idle expiry, a switch to another
 * account, or a new login to the same account. A later login never reactivates it.
 *
 * Interactive use only. Background Monitoring and reminders must take the owner from stored rows
 * and use DAOs directly, never a SessionBinding (engineering.md section 13, item 5).
 */
internal class SessionBinding private constructor(
    val userId: Long,
    private val authorized: () -> Boolean,
    /** Emits whenever the signed-in user or session deadline changes. */
    internal val changes: Flow<*>,
    private val remainingIdleMillis: () -> Long?,
    private val exclusive: (() -> Unit) -> Boolean
) {
    /** True while the original session is still the active, unexpired one. */
    fun isCurrent(): Boolean = authorized()

    /**
     * Runs [block] only while this session is current, holding the session manager's lock so the
     * session cannot end, switch or expire until [block] returns. Short, non-blocking sections only.
     * Returns whether [block] ran. Never extends the session.
     */
    fun runIfCurrent(block: () -> Unit): Boolean = exclusive(block)

    fun requireCurrent() = check(isCurrent()) { "Session ended or changed" }

    /** Suspends until this session is no longer current (logout, switch, re-login or idle expiry). */
    suspend fun awaitEnd() {
        while (isCurrent()) {
            val remaining = remainingIdleMillis() ?: return
            // Subscribing to the state first means a change between checks is never missed;
            // the bounded wait also catches idle expiry, which changes no state by itself.
            withTimeoutOrNull(remaining.coerceIn(MIN_WAIT_MILLIS, MAX_WAIT_MILLIS)) {
                changes.first { !isCurrent() }
            }
        }
    }

    /**
     * Raw observation: wraps each [source] value in a [SessionSnapshot] tagged with this binding.
     * Delivery is NOT authorization. A snapshot can be handed to a collector after the session has
     * ended (for example a hand-off that was already in progress), so consumers must accept
     * snapshots only through a [SessionDisplay] or [SessionSnapshot.valueIfCurrent]. When the
     * session ends, upstream collection is cancelled (to stop querying) and the flow completes.
     */
    fun <T : Any> observe(source: Flow<T>): Flow<SessionSnapshot<T>> = channelFlow {
        if (!isCurrent()) return@channelFlow
        val upstream = launch { source.collect { send(SessionSnapshot(this@SessionBinding, it)) } }
        awaitEnd()
        upstream.cancelAndJoin()
    }

    companion object {
        private const val MIN_WAIT_MILLIS = 1L
        private const val MAX_WAIT_MILLIS = 1_000L

        /** Production: binds to the app's single session through [LoginViewModel]. Null if [userId] is not signed in. */
        fun of(login: LoginViewModel, userId: Long): SessionBinding? {
            val stamp = login.sessionStamp(userId) ?: return null
            return SessionBinding(
                userId,
                { login.isCurrentSession(stamp) },
                combine(login.currentUserId, login.expiresAt) { user, deadline -> user to deadline },
                login::remainingIdleMillis,
                { block -> login.runIfCurrentSession(stamp, block) }
            )
        }

        /** Binds to a given [SessionManager] (tests). Null if [userId] is not signed in. */
        fun of(session: SessionManager, userId: Long): SessionBinding? {
            val stamp = session.stampFor(userId) ?: return null
            return SessionBinding(
                userId,
                { session.isCurrent(stamp) },
                combine(session.currentUserId, session.expiresAt) { user, deadline -> user to deadline },
                session::remainingIdleMillis,
                { block -> session.runIfCurrent(stamp, block) }
            )
        }
    }
}

/**
 * A value produced for one [SessionBinding]. The value is readable only while that exact session
 * (same login, same account, not expired) is still current.
 */
internal class SessionSnapshot<out T : Any> internal constructor(
    internal val origin: SessionBinding,
    private val value: T
) {
    /** The value if its originating session is current at this moment; otherwise null. */
    fun valueIfCurrent(): T? = if (origin.isCurrent()) value else null
}

/**
 * Consumer-side authorization for displayed health data: the only place a screen should take
 * records from. Bound to one [SessionBinding]:
 * - [accept] takes a snapshot only if it came from this binding and the session is current at
 *   acceptance; anything else (stale, other account, earlier or later login) is rejected and
 *   clears what is shown.
 * - [displayed] re-checks the session at every call, so once the session has ended it returns
 *   [empty] even before any further emission arrives. **It is the render boundary.**
 * - [state] carries no renderable list: each emission is a [SessionSnapshot] tagged with this
 *   binding, readable only through [SessionSnapshot.valueIfCurrent]. Use it only to trigger a
 *   redraw, then render [displayed]. A held or cached emission therefore reveals nothing after
 *   logout, idle expiry, an account switch or a new login to the same account.
 * - [collectFrom] also clears the shown records as soon as the session ends.
 *
 * Compose contract (upcoming Vital Signs screen), inside the signed-in `key(activeUserId)` block:
 * ```
 * LaunchedEffect(display) { display.collectFrom(repository.observeReadings()) }
 * display.state.collectAsState(initial = null).value  // read only to recompose on changes
 * val readings = display.displayed()                   // the only list the screen renders
 * ```
 * Never keep a list from [displayed] or [SessionSnapshot.valueIfCurrent] in remembered state,
 * a ViewModel, or across recompositions.
 *
 * Limit: a frame already drawn from records read just before the session ended stays until the
 * next redraw, which the session-change emission of [state] triggers. Drawing and session
 * changes are not coordinated by a lock, so nothing stronger is guaranteed.
 */
internal class SessionDisplay<T : Any>(private val binding: SessionBinding, private val empty: T) {
    private val accepted = MutableStateFlow(empty)

    /**
     * Redraw trigger: emits a new session-tagged snapshot when records are accepted or cleared and
     * whenever the session state changes. Not renderable state; render [displayed].
     */
    val state: Flow<SessionSnapshot<T>> =
        combine(accepted, binding.changes) { _, _ -> SessionSnapshot(binding, displayed()) }

    /** Records the screen may show right now. */
    fun displayed(): T = if (binding.isCurrent()) accepted.value else empty.also { accepted.value = it }

    /** True if [snapshot] was accepted for display. */
    fun accept(snapshot: SessionSnapshot<T>): Boolean {
        val value = if (snapshot.origin === binding) snapshot.valueIfCurrent() else null
        if (value == null) {
            clear()
            return false
        }
        accepted.value = value
        if (!binding.isCurrent()) { // Ended while publishing.
            clear()
            return false
        }
        return true
    }

    fun clear() {
        accepted.value = empty
    }

    /** Accepts snapshots from [source] until it completes or the session ends; always clears afterwards. */
    suspend fun collectFrom(source: Flow<SessionSnapshot<T>>) = coroutineScope {
        val watcher = launch {
            binding.awaitEnd()
            clear()
        }
        try {
            source.collect { accept(it) }
        } finally {
            clear()
            watcher.cancel()
        }
    }
}
