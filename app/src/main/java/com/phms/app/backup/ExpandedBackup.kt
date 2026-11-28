package com.phms.app.backup

import com.phms.app.data.AlertEntity
import com.phms.app.data.CareRecord
import com.phms.app.data.CommunicationRepository
import com.phms.app.data.DesigneeRecords
import com.phms.app.data.MedicationDoses
import com.phms.app.data.MedicationReminderPolicy
import com.phms.app.data.MonitoringRowMapper
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.ReminderSchedule
import com.phms.app.data.VitalLimitEntity
import com.phms.app.data.VitalSignEntity
import com.phms.app.monitoring.ConflictTrigger
import com.phms.app.monitoring.MedicationId
import com.phms.app.monitoring.MedicationPair
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.vitals.VitalType
import org.json.JSONArray
import org.json.JSONObject

internal class UnreadableMedicationBackup : IllegalStateException("Unreadable medication backup record")

/** V3 sections. Captured and applied only inside the maintenance transaction. */
internal class ExpandedBackup private constructor(
    private val readings: List<VitalSignEntity>,
    private val limits: List<VitalLimitEntity>,
    private val records: List<CareRecord>,
    private val schedules: Map<Long, ReminderSchedule>,
    private val alerts: List<AlertEntity>
) {
    suspend fun replace(database: PhmsDatabase, owner: Long): List<Long> {
        val care = database.careDao()
        val vital = database.vitalSignDao()
        val limit = database.vitalLimitDao()
        val monitoring = database.monitoringDao()
        val removedDoses = care.medicationIdsForRestore(owner)
        // Removing alerts also removes all their pending and final delivery rows. No producer
        // runs during import. New alert and dose ids cannot be targeted by pre-restore callbacks.
        monitoring.deleteForRestore(owner)
        vital.deleteForRestore(owner)
        limit.deleteForRestore(owner)
        care.deleteRestoredRecords(owner)

        val vitalIds = mutableMapOf<Long, Long>()
        for (reading in readings.sortedBy { it.id }) {
            vitalIds[reading.id] = vital.insert(reading.copy(id = 0))
        }
        for (row in limits) limit.insert(row.copy(id = 0))

        val doseIds = mutableMapOf<Long, Long>()
        for (record in records.filter { it.kind != DesigneeRecords.KIND }.sortedBy { it.id }) {
            val schedule = schedules[record.id]
            if (schedule == null) {
                care.insert(record.copy(id = 0))
                continue
            }
            val paused = record.status == MedicationDoses.RECORDED || record.status == MedicationDoses.PAUSED_AFTER_RESTORE
            val restored = schedule.copy(
                series = schedule.series?.takeUnless { it == record.id }?.let(doseIds::getValue),
                reservation = null,
                reservedAt = null,
                restoredHistory = !paused
            )
            doseIds[record.id] = care.insert(record.copy(
                id = 0, details = restored.encode(),
                status = if (paused) MedicationDoses.PAUSED_AFTER_RESTORE else record.status
            ))
        }

        // Historical contact rows are validated on decode. The live directory is authoritative.
        val restoredVitals = vitalIds.values.toHashSet()
        val restoredDoses = doseIds.values.toHashSet()
        fun historicalId(id: Long, mapped: Map<Long, Long>, restored: Set<Long>): Long =
            mapped[id] ?: id.also { require(it !in restored) { "Historical backup identity collision" } }
        fun readingId(id: Long) = historicalId(id, vitalIds, restoredVitals)
        fun doseId(id: Long) = historicalId(id, doseIds, restoredDoses)
        for (row in alerts.sortedBy { it.id }) {
            val event = when (val source = checkNotNull(MonitoringRowMapper.alertRecord(row)).event) {
                is MonitoringEvent.VitalOutOfLimit -> source.copy(readingId = readingId(source.readingId))
                is MonitoringEvent.MissedDose -> source.copy(doseEventId = doseId(source.doseEventId))
                is MonitoringEvent.MedicationConflict -> {
                    val trigger = when (val t = source.trigger) {
                        is ConflictTrigger.AtDoseTime -> ConflictTrigger.AtDoseTime(doseId(t.doseEventId))
                        is ConflictTrigger.AtScheduling -> ConflictTrigger.AtScheduling(MedicationId(doseId(t.medicationId.value)))
                    }
                    source.copy(trigger = trigger, pair = MedicationPair.of(
                        MedicationId(doseId(source.pair.low.value)), MedicationId(doseId(source.pair.high.value))
                    ))
                }
            }
            val restored = MonitoringRowMapper.alertEntity(event).copy(seenAt = row.seenAt, dismissedAt = row.dismissedAt)
            require(monitoring.insertAlert(restored) > 0) { "Duplicate restored alert" }
        }
        return removedDoses
    }

    companion object {
        suspend fun captureInto(database: PhmsDatabase, owner: Long, root: JSONObject) {
            root.put("vitalReadings", encode(database.vitalSignDao().readingsForBackup(owner)) {
                JSONObject().put("id", it.id).put("type", it.type).put("unit", it.unit)
                    .put("first", it.value1).put("second", it.value2 ?: JSONObject.NULL)
                    .put("recordedAt", it.recordedAt).put("updatedAt", it.updatedAt).put("outOfLimit", it.outOfLimit)
            })
            root.put("vitalLimits", encode(database.vitalLimitDao().limitsForBackup(owner)) {
                JSONObject().put("type", it.type).put("min1", it.min1).put("max1", it.max1)
                    .put("min2", it.min2 ?: JSONObject.NULL).put("max2", it.max2 ?: JSONObject.NULL)
            })
            root.put("careRecords", encode(database.careDao().backupRecords(owner)) {
                val details = if (it.kind == MedicationDoses.KIND) {
                    val schedule = ReminderSchedule.decode(it.details) ?: throw UnreadableMedicationBackup()
                    schedule.copy(reservation = null, reservedAt = null).encode()
                } else it.details
                JSONObject().put("id", it.id).put("kind", it.kind).put("title", it.title)
                    .put("details", details).put("status", it.status).put("created", it.created)
            })
            root.put("alerts", encode(database.monitoringDao().alerts(owner)) {
                JSONObject().put("id", it.id).put("type", it.type).put("key", it.eventKey)
                    .put("sourceId", it.sourceId).put("revision", it.sourceRevision).put("sourceCode", it.sourceCode)
                    .put("occurredAt", it.occurredAt).put("detectedAt", it.detectedAt).put("urgency", it.urgency)
                    .put("seenAt", it.seenAt ?: JSONObject.NULL).put("dismissedAt", it.dismissedAt ?: JSONObject.NULL)
            })
        }

        fun decode(root: JSONObject, owner: Long, maxRows: Int, allowHistoricalContacts: Boolean): ExpandedBackup {
            fun <T> section(name: String, fields: Set<String>, read: (JSONObject) -> T): List<T> {
                val rows = root.getJSONArray(name)
                require(rows.length() <= maxRows) { "Too many backup records" }
                return List(rows.length()) {
                    val row = rows.getJSONObject(it)
                    require(row.keys().asSequence().toSet() == fields) { "Invalid backup row fields" }
                    read(row)
                }
            }
            val readings = section("vitalReadings", setOf("id", "type", "unit", "first", "second",
                "recordedAt", "updatedAt", "outOfLimit")) { item ->
                val type = requireNotNull(VitalType.fromCode(item.text("type")))
                val first = item.number("first")
                val second = item.nullableNumber("second")
                val unit = item.text("unit")
                require(unit in type.allowedUnits && first in type.possibleFirst)
                require(type.possibleSecond?.let { second != null && second in it } ?: (second == null))
                VitalSignEntity(item.id(), owner, type.code, first, second, unit, item.integer("recordedAt"),
                    item.integer("updatedAt").also { require(it >= 0) }, item.get("outOfLimit") as? Boolean
                        ?: throw IllegalArgumentException("Invalid reading status"))
            }
            val byReading = unique(readings, VitalSignEntity::id)
            val limits = section("vitalLimits", setOf("type", "min1", "max1", "min2", "max2")) { item ->
                val type = requireNotNull(VitalType.fromCode(item.text("type")))
                val min = item.number("min1")
                val max = item.number("max1")
                val min2 = item.nullableNumber("min2")
                val max2 = item.nullableNumber("max2")
                require(min >= 0 && min < max && max <= type.possibleFirst.max)
                require(type.possibleSecond?.let { min2 != null && max2 != null && min2 >= 0 && min2 < max2 && max2 <= it.max }
                    ?: (min2 == null && max2 == null))
                VitalLimitEntity(userId = owner, type = type.code, min1 = min, max1 = max, min2 = min2, max2 = max2)
            }
            unique(limits, VitalLimitEntity::type)
            val schedules = mutableMapOf<Long, ReminderSchedule>()
            val records = section("careRecords", setOf("id", "kind", "title", "details", "status", "created")) { item ->
                val row = CareRecord(item.id(), owner, item.text("kind"), item.text("title"), item.text("details"),
                    item.text("status"), item.integer("created"))
                require(row.created > 0 && row.title.isNotBlank())
                when (row.kind) {
                    MedicationDoses.KIND -> {
                        val schedule = requireNotNull(ReminderSchedule.decode(row.details))
                        require(schedule.dosage.isNotBlank() && schedule.frequency in setOf("Once", "Daily") &&
                            schedule.start <= schedule.end && schedule.remindersSent in 0..MedicationReminderPolicy.MAX_REMINDERS &&
                            (schedule.interactionAcknowledgedAt ?: 1) > 0)
                        val status = row.status.substringBefore(" @ ")
                        require(status in MedicationDoses.FINAL_STATUSES || status == MedicationDoses.RECORDED ||
                            status == MedicationDoses.PAUSED_AFTER_RESTORE || status == MedicationDoses.SKIPPED_DURING_RESUME)
                        require(row.status == status || status == MedicationDoses.TAKEN_SELF_REPORTED &&
                            (row.status.substringAfter(" @ ").toLongOrNull() ?: 0) > 0)
                        schedules[row.id] = schedule
                    }
                    CommunicationRepository.OUTGOING -> require(row.status == CommunicationRepository.COMPOSER_OPENED)
                    CommunicationRepository.REPLY -> require(row.status == "Read" || row.status == "Unread")
                    DesigneeRecords.KIND -> {
                        require(allowHistoricalContacts) { "Unexpected contact in newer backup" }
                        requireNotNull(DesigneeRecords.decode(row))
                    }
                    else -> throw IllegalArgumentException("Unknown backup record type")
                }
                row
            }
            val byRecord = unique(records, CareRecord::id)
            val openSeries = mutableSetOf<Long>()
            for ((id, schedule) in schedules) {
                val series = schedule.series ?: id
                val row = byRecord.getValue(id)
                val rootDose = byRecord[series]
                val rootSchedule = schedules[series]
                require(rootDose != null && rootSchedule != null && (rootSchedule.series ?: series) == series &&
                    series <= id && rootDose.title == row.title && rootDose.created <= row.created) { "Invalid medication series" }
                if (row.status == MedicationDoses.RECORDED || row.status == MedicationDoses.PAUSED_AFTER_RESTORE) {
                    require(openSeries.add(series)) { "Duplicate open dose in medication series" }
                }
            }
            val alerts = section("alerts", setOf("id", "type", "key", "sourceId", "revision", "sourceCode",
                "occurredAt", "detectedAt", "urgency", "seenAt", "dismissedAt")) { item ->
                val row = AlertEntity(item.id(), owner, item.text("type"), item.text("key"), item.positive("sourceId"),
                    item.integer("revision"), item.text("sourceCode"), item.integer("occurredAt"), item.integer("detectedAt"),
                    item.text("urgency"), item.nullableInteger("seenAt"), item.nullableInteger("dismissedAt"))
                fun medication(id: Long, rootOnly: Boolean = false) {
                    if (id !in byRecord) return // Historical event with no surviving source row.
                    val schedule = requireNotNull(schedules[id]) { "Alert points to a non-medication record" }
                    if (rootOnly) require((schedule.series ?: id) == id) { "Alert points to a dose instead of its series" }
                }
                when (val event = requireNotNull(MonitoringRowMapper.alertRecord(row)).event) {
                    is MonitoringEvent.VitalOutOfLimit -> byReading[event.readingId]?.let {
                        require(it.type == event.vitalTypeCode && event.revision <= it.updatedAt)
                    }
                    is MonitoringEvent.MissedDose -> {
                        medication(event.doseEventId)
                        byRecord[event.doseEventId]?.let { require(it.status in MedicationDoses.MISSED_STATUSES) }
                    }
                    is MonitoringEvent.MedicationConflict -> {
                        medication(event.pair.low.value, rootOnly = true)
                        medication(event.pair.high.value, rootOnly = true)
                        when (val trigger = event.trigger) {
                            is ConflictTrigger.AtDoseTime -> {
                                medication(trigger.doseEventId)
                                schedules[trigger.doseEventId]?.let {
                                    require((it.series ?: trigger.doseEventId) in
                                        listOf(event.pair.low.value, event.pair.high.value))
                                }
                            }
                            is ConflictTrigger.AtScheduling -> {
                                medication(trigger.medicationId.value, rootOnly = true)
                                require(trigger.medicationId == event.pair.low || trigger.medicationId == event.pair.high)
                            }
                        }
                    }
                }
                row
            }
            unique(alerts, AlertEntity::id)
            unique(alerts, AlertEntity::eventKey)
            return ExpandedBackup(readings, limits, records, schedules, alerts)
        }

        private fun <T> encode(rows: List<T>, write: (T) -> JSONObject) =
            JSONArray().apply { rows.forEach { put(write(it)) } }

        private fun <T, K> unique(rows: List<T>, key: (T) -> K): Map<K, T> =
            rows.associateBy(key).also { require(it.size == rows.size) { "Duplicate backup identifiers" } }

        private fun JSONObject.text(key: String): String =
            get(key) as? String ?: throw IllegalArgumentException("Invalid backup text")
        private fun JSONObject.integer(key: String): Long = when (val value = get(key)) {
            is Int -> value.toLong()
            is Long -> value
            else -> throw IllegalArgumentException("Invalid backup integer")
        }
        private fun JSONObject.positive(key: String): Long = integer(key).also { require(it > 0) }
        private fun JSONObject.id(): Long = positive("id")
        private fun JSONObject.number(key: String): Double =
            (get(key) as? Number)?.toDouble()?.takeIf(Double::isFinite)
                ?: throw IllegalArgumentException("Invalid backup measurement")
        private fun JSONObject.nullableNumber(key: String) = if (get(key) == JSONObject.NULL) null else number(key)
        private fun JSONObject.nullableInteger(key: String) = if (get(key) == JSONObject.NULL) null else integer(key)
    }
}
