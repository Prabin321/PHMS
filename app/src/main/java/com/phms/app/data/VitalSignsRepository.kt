package com.phms.app.data

import androidx.room.withTransaction
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionDisplay
import com.phms.app.session.SessionSnapshot
import com.phms.app.monitoring.EventDeliveryPlan
import com.phms.app.monitoring.AuthorizedDesignees
import com.phms.app.monitoring.DesigneeDirectory
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.monitoring.MonitoringEventWriter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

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
    private val session: SessionBinding,
    /** Designee Stage 3: emergency contacts are resolved inside the reading's transaction. */
    private val designees: DesigneeDirectory = RoomDesigneeDirectory(database)
) {
    /** The signed-in account this repository reads and writes for. */
    val userId = session.userId

    /** True while this repository's login session is still current. Re-check at every render. */
    fun isSessionCurrent(): Boolean = session.isCurrent()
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

    /** One owner-scoped snapshot for an explicit search, in the same order as the readings screen. */
    suspend fun readingsForSearch(): List<VitalSignEntity> =
        authorizedRead { readings.observeForUser(userId).first() }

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

    /**
     * Owner-scoped operations available only inside [inTransaction]. Callers cannot create one,
     * and the one they receive stops working when that transaction ends: every call checks that
     * the transaction is still running on the calling thread and that the session is current,
     * so a leaked reference cannot read or write after commit, rollback, logout, an account
     * switch or idle expiry. All calls stay scoped to this repository's account.
     */
    interface VitalsTransaction {
        suspend fun reading(id: Long): VitalSignEntity?
        suspend fun limits(type: String): VitalLimitEntity?
        suspend fun insert(reading: VitalSignEntity): Long
        suspend fun update(
            id: Long, value1: Double, value2: Double?, unit: String, recordedAt: Long, updatedAt: Long, outOfLimit: Boolean
        ): Boolean

        /**
         * MON-004 writer bound to this same transaction (proposed Room v10): records an event and
         * its initial deliveries so they commit or roll back with the reading. Same guards as every
         * other operation here.
         */
        val monitoring: MonitoringEventWriter
    }

    /**
     * Bound to the one authorized transaction that created it: the thread Room runs that
     * transaction on, and an open flag cleared when it ends. Reads are re-checked after the DAO
     * call resumes, so data is never returned once the session has ended or changed.
     */
    private inner class ActiveTransaction(private val owner: Thread) : VitalsTransaction {
        @Volatile var open = true

        private fun guard() {
            check(open) { "Transaction already finished" }
            check(Thread.currentThread() === owner) { "Not inside the authorized transaction" }
            check(database.inTransaction()) { "Not inside the authorized transaction" }
            session.requireCurrent()
        }

        override suspend fun reading(id: Long): VitalSignEntity? {
            guard()
            val result = readings.getById(id, userId)
            guard()
            return result
        }

        override suspend fun limits(type: String): VitalLimitEntity? {
            guard()
            val result = limits.getForUserAndType(userId, type)
            guard()
            return result
        }

        override suspend fun insert(reading: VitalSignEntity): Long {
            guard()
            return readings.insert(reading.copy(id = 0, userId = userId))
        }

        override suspend fun update(
            id: Long, value1: Double, value2: Double?, unit: String, recordedAt: Long, updatedAt: Long, outOfLimit: Boolean
        ): Boolean {
            guard()
            return readings.updateReading(id, userId, value1, value2, unit, recordedAt, updatedAt, outOfLimit) == 1
        }

        override val monitoring: MonitoringEventWriter = object : MonitoringEventWriter {
            override val ownerId: Long get() = userId

            /**
             * Insert-or-ignore on the (owner, event key) unique index is the deduplication
             * authority; deliveries are inserted only with a newly inserted alert. Any failure
             * propagates and rolls back the whole transaction, reading included.
             */
            override suspend fun record(plan: EventDeliveryPlan): MonitoringEventWriter.RecordResult {
                guard()
                require(plan.event.userId == userId) { "Event belongs to another account" }
                val result = MonitoringRecorder.recordInTransaction(database, plan)
                guard()
                return result
            }

            /** The owner's eligible designees for [event], read inside this transaction (session-checked before and after). */
            override suspend fun designeesFor(event: MonitoringEvent): AuthorizedDesignees {
                guard()
                require(event.userId == userId) { "Event belongs to another account" }
                val resolved = AuthorizedDesignees.resolve(designees, event)
                guard()
                return resolved
            }
        }
    }

    /**
     * Runs [block] in one Room transaction (Room serializes write transactions), so a decision
     * based on what [block] reads (the existing reading, the limits in force) is made on the same
     * data it writes. Same session rules as every write: checked before, on every operation, and
     * finally after [block] inside the transaction, which is the authorization point.
     */
    suspend fun <T> inTransaction(block: suspend VitalsTransaction.() -> T): T = authorizedWrite {
        val transaction = ActiveTransaction(Thread.currentThread())
        try {
            transaction.block()
        } finally {
            transaction.open = false
        }
    }

    /** VIT-004: remove this account's customized limits for [type] so the defaults apply again. */
    suspend fun resetLimits(type: String): Boolean =
        authorizedWrite { limits.deleteForUserAndType(userId, type) == 1 }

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
