package com.phms.app.data

import androidx.room.withTransaction
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionDisplay
import com.phms.app.session.SessionSnapshot
import kotlinx.coroutines.flow.Flow

/**
 * Vital Signs data access for one interactive login session (VIT-001 to VIT-004, MON-004).
 *
 * Create it inside the signed-in `key(activeUserId)` block in MainActivity with
 * `SessionBinding.of(login, userId)`; there is no constructor without a session binding. Every
 * row it writes is owned by the bound user (callers cannot choose the owner), and every DAO call
 * stays scoped by that user ID.
 *
 * Session rules (all [IllegalStateException] "Session ended or changed"):
 * - Point reads check the session before querying and again before returning, so a read that was
 *   in flight when the session changed throws instead of returning data.
 * - Writes run in one Room transaction. The authorization point is the final session check
 *   inside that transaction, after the statement: if the session ended or changed before it, the
 *   transaction rolls back and nothing is saved. A write that passed it commits even if logout
 *   happens while Room is committing; it is still owned by the bound user. There is no lock
 *   between the session and the transaction, so "authorized at the final check" is the guarantee.
 * - Observed lists are raw [SessionSnapshot]s. Delivery is not authorization: a screen must
 *   accept them through [newDisplay] / [SessionDisplay], which re-checks the session when a
 *   snapshot is accepted and at every read, and clears when the session ends.
 *
 * Interactive use only. Background Monitoring must use [VitalSignDao]/[VitalLimitDao] with the
 * owner taken from stored rows, not this class. Validation (VIT-002) and limit checks (VIT-004)
 * belong to the Vital Signs feature. No default limits are created (open team decision).
 */
internal class VitalSignsRepository(
    private val database: PhmsDatabase,
    private val session: SessionBinding
) {
    private val userId = session.userId
    private val readings = database.vitalSignDao()
    private val limits = database.vitalLimitDao()

    init {
        require(userId > 0) { "Invalid account" }
    }

    /** Raw, session-tagged lists. Display them only through a [SessionDisplay] for the same binding. */
    fun observeReadings(): Flow<SessionSnapshot<List<VitalSignEntity>>> =
        session.observe(readings.observeForUser(userId))

    fun observeReadings(type: String): Flow<SessionSnapshot<List<VitalSignEntity>>> =
        session.observe(readings.observeForUserByType(userId, type))

    fun observeLimits(): Flow<SessionSnapshot<List<VitalLimitEntity>>> = session.observe(limits.observeForUser(userId))

    /**
     * A consumer for this repository's session: run `display.collectFrom(observeReadings())`, read
     * `display.state` only to trigger recomposition, and render only `display.displayed()`.
     */
    fun <T : Any> newDisplay(empty: T): SessionDisplay<T> = SessionDisplay(session, empty)

    suspend fun findReading(id: Long): VitalSignEntity? = authorizedRead { readings.getById(id, userId) }

    suspend fun limitsFor(type: String): VitalLimitEntity? =
        authorizedRead { limits.getForUserAndType(userId, type) }

    /** VIT-001. The id and owner of [reading] are ignored; returns the new reading's id. */
    suspend fun addReading(reading: VitalSignEntity): Long =
        authorizedWrite { readings.insert(reading.copy(id = 0, userId = userId)) }

    /** VIT-003. Type and owner cannot change. False if the reading is not this account's. */
    suspend fun editReading(
        id: Long,
        value1: Double,
        value2: Double?,
        unit: String,
        recordedAt: Long,
        updatedAt: Long,
        outOfLimit: Boolean
    ): Boolean = authorizedWrite {
        readings.updateReading(id, userId, value1, value2, unit, recordedAt, updatedAt, outOfLimit) == 1
    }

    suspend fun deleteReading(id: Long): Boolean = authorizedWrite { readings.deleteById(id, userId) == 1 }

    /** VIT-004 / MON-004: insert or replace this account's limits for [limit]'s type. */
    suspend fun saveLimits(limit: VitalLimitEntity) {
        authorizedWrite { limits.save(limit.copy(id = 0, userId = userId)) }
    }

    private suspend fun <T> authorizedRead(read: suspend () -> T): T {
        session.requireCurrent()
        val result = read()
        session.requireCurrent()
        return result
    }

    private suspend fun <T> authorizedWrite(write: suspend () -> T): T {
        session.requireCurrent()
        return database.withTransaction {
            session.requireCurrent()
            val result = write()
            session.requireCurrent() // Throwing here rolls the transaction back.
            result
        }
    }
}
