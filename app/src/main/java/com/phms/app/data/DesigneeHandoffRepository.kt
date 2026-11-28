package com.phms.app.data

import com.phms.app.monitoring.AlertRecord
import com.phms.app.monitoring.ComposerLauncher
import com.phms.app.monitoring.DeliveryRecord
import com.phms.app.monitoring.DesigneeHandoffProcessor
import com.phms.app.monitoring.DesigneeMutationGate
import com.phms.app.monitoring.HandoffResult
import com.phms.app.monitoring.Recipient
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionDisplay
import com.phms.app.session.SessionSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Designee Delivery Stage 4: the Alerts screen's emergency-contact handoffs for one interactive
 * login ([SessionBinding]). Reads are session-tagged snapshots of this account's designee rows in
 * the one Monitoring outbox, with the contact's current name. A handoff goes through the shared
 * [DesigneeHandoffProcessor] (claim, gate, re-check of contact and consent, launch, recorded
 * result); the launch itself is refused if this login is no longer current at that instant.
 * Nothing here runs in the background or opens anything on its own.
 */
internal class DesigneeHandoffRepository(
    private val database: PhmsDatabase,
    private val session: SessionBinding,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val gate: Mutex = DesigneeMutationGate.mutex,
    gateWaitMillis: Long = DesigneeHandoffProcessor.DEFAULT_GATE_WAIT_MILLIS,
    /** The final checks and the composer launch run on the main thread, where Activities are started. */
    launchContext: kotlin.coroutines.CoroutineContext = kotlinx.coroutines.Dispatchers.Main.immediate
) {
    val userId: Long get() = session.userId
    private val processor = DesigneeHandoffProcessor(RoomDesigneeDeliveryAttempts(database), RoomDesigneeDirectory(database), nowMillis,
        gate = gate, gateWaitMillis = gateWaitMillis, launchContext = launchContext)
    private val store = AlertDeliveryStore(database)

    /** One handoff and its alert; [contactName] is null if the contact was deleted or cannot be read. */
    data class Entry(val deliveryId: Long, val record: DeliveryRecord, val alert: AlertRecord, val contactName: String?) {
        override fun toString(): String = "Entry(delivery=$deliveryId)"
    }

    fun isSessionCurrent(): Boolean = session.isCurrent()

    fun newDisplay(): SessionDisplay<List<Entry>> = SessionDisplay(session, emptyList())

    /** This account's designee handoffs, newest alert first; rows that fail validation are left out. */
    fun observeHandoffs(): Flow<SessionSnapshot<List<Entry>>> = session.observe(
        combine(database.monitoringDao().observeDesigneeDeliveries(userId), database.careDao().observeDesignees(userId)) { rows, contacts ->
            val names = contacts.filter { it.userId == userId }.mapNotNull(DesigneeRecords::decode).associate { it.id to it.name }
            rows.mapNotNull { row ->
                val record = MonitoringRowMapper.deliveryRecord(row) ?: return@mapNotNull null
                val alert = MonitoringRowMapper.alertRecord(row.alert) ?: return@mapNotNull null
                val recipient = record.identity.recipient as? Recipient.Designee ?: return@mapNotNull null
                if (record.ownerId != userId) return@mapNotNull null
                Entry(row.delivery.id, record, alert, names[recipient.contactId])
            }
        }
    )

    /**
     * Finalizes this account's handoffs that are 24 hours old or more (when the screen is shown or
     * resumed). Holds the gate, so it never finalizes a row that a live handoff is about to complete.
     */
    suspend fun expireStale(): Int {
        session.requireCurrent()
        return gate.withLock { store.expireDesigneeHandoffs(userId, nowMillis()) }
    }

    /**
     * Hands delivery [deliveryId] to [launcher], on the user's tap. The processor uses the alert's
     * persisted owner and refuses another account's delivery. The authorization point is the launch
     * itself: it runs inside [SessionBinding.runIfCurrent], so a logout, account switch or idle
     * expiry that took effect before it means NOT_STARTED (claim released unspent), and one that
     * comes later cannot interleave with `startActivity`. The session is never extended here.
     */
    suspend fun handOff(deliveryId: Long, launcher: ComposerLauncher): HandoffResult {
        session.requireCurrent()
        return processor.handOff(deliveryId, userId, launcher, authorize = session::runIfCurrent)
    }
}
