package com.phms.app.data

import androidx.room.withTransaction
import com.phms.app.monitoring.AlertReadRules
import com.phms.app.monitoring.AlertReadState
import com.phms.app.monitoring.AlertRecord
import com.phms.app.monitoring.ReadTransition
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionDisplay
import com.phms.app.session.SessionSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * MON-004 alerts for one interactive login session (Alerts screen). Same contract as
 * [VitalSignsRepository]: bound to a [SessionBinding] from the single SessionManager; lists are
 * session-tagged snapshots rendered only through a [SessionDisplay]; every write checks the
 * session before and finally inside its transaction. All queries are scoped to [userId]; rows
 * that fail validation are left out rather than shown.
 */
internal class MonitoringRepository(
    private val database: PhmsDatabase,
    private val session: SessionBinding
) {
    val userId = session.userId
    private val dao = database.monitoringDao()

    init {
        require(userId > 0) { "Invalid account" }
    }

    fun isSessionCurrent(): Boolean = session.isCurrent()

    /** Raw, session-tagged alerts (newest first). Display only through [newDisplay]. */
    fun observeAlerts(): Flow<SessionSnapshot<List<AlertRecord>>> =
        session.observe(dao.observeAlerts(userId).map { rows -> rows.mapNotNull(MonitoringRowMapper::alertRecord).filter { it.ownerId == userId } })

    fun newDisplay(): SessionDisplay<List<AlertRecord>> = SessionDisplay(session, emptyList())

    sealed interface ReadChange {
        data object Changed : ReadChange
        data object Unchanged : ReadChange
        /** No such alert for this account (or it is malformed). */
        data object NotFound : ReadChange
        /** The row changed between reading and writing; nothing was written. */
        data object Conflict : ReadChange
    }

    suspend fun markSeen(alertId: Long, nowMillis: Long): ReadChange =
        change(alertId) { AlertReadRules.markSeen(it, userId, nowMillis) }

    suspend fun dismiss(alertId: Long, nowMillis: Long): ReadChange =
        change(alertId) { AlertReadRules.dismiss(it, userId, nowMillis) }

    private suspend fun change(alertId: Long, rule: (AlertRecord) -> ReadTransition): ReadChange {
        session.requireCurrent()
        return database.withTransaction {
            session.requireCurrent()
            val row = dao.alert(alertId, userId) ?: return@withTransaction ReadChange.NotFound
            val record = MonitoringRowMapper.alertRecord(row) ?: return@withTransaction ReadChange.NotFound
            val result = when (val transition = rule(record)) {
                is ReadTransition.Unchanged -> ReadChange.Unchanged
                is ReadTransition.Changed -> {
                    val (seenAt, dismissedAt) = when (val state = transition.record.readState) {
                        AlertReadState.Unread -> null to null
                        is AlertReadState.Seen -> state.seenAt to null
                        is AlertReadState.Dismissed -> state.seenAt to state.dismissedAt
                    }
                    if (dao.updateReadState(alertId, userId, seenAt, dismissedAt, row.seenAt, row.dismissedAt) == 1) ReadChange.Changed
                    else ReadChange.Conflict
                }
            }
            session.requireCurrent() // Final check: throwing here rolls the change back.
            result
        }
    }
}
