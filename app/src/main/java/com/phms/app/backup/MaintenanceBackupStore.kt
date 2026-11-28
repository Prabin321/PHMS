package com.phms.app.backup

import androidx.room.withTransaction
import com.phms.app.data.DailyPlanEntity
import com.phms.app.data.DoctorEntity
import com.phms.app.data.FoodEntity
import com.phms.app.data.MedicineTypeEntity
import com.phms.app.data.NoteDetailsEntity
import com.phms.app.data.NoteEntity
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.WeightEntity
import com.phms.app.monitoring.DesigneeMutationGate
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Versioned snapshot of persistent, account-owned health data.
 * No credentials or verifier material. Cloud transport must encrypt with
 * EncryptedBackupCodec BEFORE transmitting, verify upload and authenticate
 * the downloaded envelope BEFORE passing decoded bytes to restore().
 */
internal class MaintenanceBackupStore(private val database: PhmsDatabase) {
    suspend fun capture(userId: Long, stillActive: () -> Boolean): ByteArray =
        database.withTransaction {
            check(stillActive()) { "Session ended" }
            val user = database.userDao().findById(userId) ?: error("Account unavailable")
            val health = database.healthRecordsDao()
            val doctors = database.doctorDao().listForUser(userId)
            val types = database.medicineTypeDao().listOwnedEntities(userId)
            val food = health.foods(userId)
            val plans = health.plans(userId)
            val weights = health.weights(userId)
            val notes = health.notes(userId)
            val data = JSONObject()
                .put("format", FORMAT)
                .put("version", VERSION)
                .put("ownerId", userId)
                .put("ownerLoginKey", user.loginIdKey)
                .put("doctors", JSONArray().apply {
                    doctors.forEach { d -> put(JSONObject()
                        .put("id", d.id).put("name", d.name)
                        .put("specialty", d.specialty).put("phone", d.phone)
                        .put("email", d.email).put("phoneRegion", d.phoneRegion)
                        .put("phoneDialingCode", d.phoneDialingCode)
                        .put("phoneExtension", d.phoneExtension)) }
                })
                .put("medicineTypes", JSONArray().apply {
                    types.forEach { t -> put(JSONObject().put("id", t.id)
                        .put("name", t.name).put("normalizedName", t.normalizedName)) }
                })
                .put("foods", JSONArray().apply {
                    food.forEach { f -> put(JSONObject().put("id", f.id)
                        .put("day", f.day).put("name", f.name)
                        .put("calories", f.calories).put("dietType", f.dietType)) }
                })
                .put("dailyPlans", JSONArray().apply {
                    plans.forEach { p -> put(JSONObject().put("day", p.day)
                        .put("name", p.name).put("target", p.target)
                        .put("adjustment", p.adjustment).put("burned", p.burned)) }
                })
                .put("weights", JSONArray().apply {
                    weights.forEach { w -> put(JSONObject().put("day", w.day)
                        .put("kilograms", w.kilograms)) }
                })
                .put("notes", JSONArray().apply {
                    notes.forEach { n ->
                        val detail = health.details(n.id)
                        if (n.type == "APPOINTMENT") validateAppointment(detail?.fields)
                        put(JSONObject().put("id", n.id).put("type", n.type)
                            .put("title", n.title).put("message", n.message)
                            .put("priority", n.priority).put("author", n.author)
                            .put("day", n.day).put("fields", detail?.fields)
                            .put("favorite", detail?.favorite ?: false))
                    }
                })
            ExpandedBackup.captureInto(database, userId, data)
            ExpandedBackup.decode(data, userId, MAX_ROWS, allowHistoricalContacts = false)
            check(stillActive()) { "Session changed" }
            data.toString().toByteArray(Charsets.UTF_8).also {
                require(it.size <= MAX_BYTES) { "Backup exceeds safe size limit" }
            }
        }

    /**
     * The caller must verify the authenticated encryption envelope before invoking.
     * Parse and validate all records first. One Room transaction replaces only the
     * intended user's rows; errors roll back changes, preserving all other accounts.
     * Returns removed dose IDs only after commit, for best-effort notification cleanup.
     */
    suspend fun restore(userId: Long, plaintext: ByteArray, stillActive: () -> Boolean): List<Long> {
        require(userId > 0 && plaintext.size <= MAX_BYTES) { "Invalid backup size" }
        val root = parseBackupJson(plaintext)
        val version = root.int("version")
        require(root.get("format") == FORMAT) { "Unrecognized backup format" }
        if (root.integer("ownerId") != userId) throw BackupAccountMismatch()
        val loginKey = root.text("ownerLoginKey")
        val fields = root.keys().asSequence().toSet()
        val canonical = when {
            version == 2 && fields == CORE_FIELDS -> null
            version == 3 && fields == CORE_FIELDS + "roomV11" -> ExpandedBackupRows.toCanonical(root.getJSONObject("roomV11"), userId)
            (version == 3 || version == VERSION) && fields == CORE_FIELDS + EXPANDED_FIELDS -> root
            else -> throw IllegalArgumentException("Unsupported backup version or layout")
        }
        val expanded = canonical?.let {
            ExpandedBackup.decode(it, userId, MAX_ROWS, allowHistoricalContacts = version == 3)
        }

        fun array(name: String): JSONArray = root.getJSONArray(name).also {
            require(it.length() <= MAX_ROWS) { "Too many rows in $name" }
        }
        fun JSONObject.optional(name: String): String? = if (isNull(name)) null else text(name)
        fun JSONObject.positiveId(): Long = integer("id").also {
            require(it > 0L) { "Invalid record ID" }
        }
        fun <T> decode(name: String, required: Set<String>, optional: Set<String> = emptySet(), read: (JSONObject) -> T): List<T> {
            val input = array(name)
            return List(input.length()) {
                val row = input.getJSONObject(it)
                val keys = row.keys().asSequence().toSet()
                require(keys.containsAll(required) && (required + optional).containsAll(keys)) { "Invalid backup row fields" }
                read(row)
            }
        }

        val doctorIds = mutableSetOf<Long>()
        val doctors = decode("doctors", setOf("id", "name"),
            setOf("specialty", "phone", "email", "phoneRegion", "phoneDialingCode", "phoneExtension")) { item ->
            val id = item.positiveId()
            val name = item.text("name").trim()
            val phone = item.optional("phone")
            val email = item.optional("email")
            require(doctorIds.add(id) && name.isNotBlank() &&
                (!phone.isNullOrBlank() || !email.isNullOrBlank())) { "Invalid doctor" }
            DoctorEntity(id = id, userId = userId, name = name,
                specialty = item.optional("specialty"), phone = phone, email = email,
                phoneRegion = item.optional("phoneRegion"),
                phoneDialingCode = item.optional("phoneDialingCode"),
                phoneExtension = item.optional("phoneExtension"))
        }

        val typeIds = mutableSetOf<Long>()
        val typeNames = mutableSetOf<String>()
        val types = decode("medicineTypes", setOf("id", "name", "normalizedName")) { item ->
            val id = item.positiveId()
            val name = item.text("name").trim()
            val normalized = name.lowercase(Locale.ROOT)
            require(typeIds.add(id) && name.isNotEmpty() && typeNames.add(normalized) &&
                item.text("normalizedName") == normalized) { "Invalid medicine type" }
            MedicineTypeEntity(id, userId, name, normalized)
        }

        val foodIds = mutableSetOf<Long>()
        val foods = decode("foods", setOf("id", "day", "name", "calories", "dietType")) { item ->
            val id = item.positiveId()
            val day = item.text("day")
            val name = item.text("name")
            val calories = item.int("calories")
            val kind = item.text("dietType")
            require(foodIds.add(id) && day.isNotBlank() && name.isNotBlank() &&
                kind.isNotBlank() && calories >= 0) { "Invalid food" }
            FoodEntity(id, userId, day, name, calories, kind)
        }

        val planDays = mutableSetOf<String>()
        val plans = decode("dailyPlans", setOf("day", "name", "adjustment", "burned"), setOf("target")) { item ->
            val day = item.text("day")
            val name = item.text("name")
            val target = if (item.isNull("target")) null else item.int("target")
            val adjustment = item.integer("adjustment")
            val burned = item.int("burned")
            require(day.isNotBlank() && planDays.add(day) && name.isNotBlank() &&
                (target == null || target > 0) && burned >= 0) { "Invalid diet plan" }
            DailyPlanEntity(userId, day, name, target, adjustment, burned)
        }

        val weightDays = mutableSetOf<String>()
        val weights = decode("weights", setOf("day", "kilograms")) { item ->
            val day = item.text("day")
            val kg = (item.get("kilograms") as? Number)?.toDouble() ?: throw IllegalArgumentException("Invalid weight")
            require(day.isNotBlank() && weightDays.add(day) && kg.isFinite() && kg > 0) {
                "Invalid weight"
            }
            WeightEntity(userId, day, kg)
        }

        val noteIds = mutableSetOf<Long>()
        val notesAndDetails = decode("notes",
            setOf("id", "type", "title", "message", "priority", "author", "day", "favorite"), setOf("fields")) { item ->
            val id = item.positiveId()
            val kind = item.text("type")
            val title = item.text("title")
            val priority = item.int("priority")
            val day = item.text("day")
            require(noteIds.add(id) &&
                (kind in LEGACY_NOTE_TYPES || kind == "APPOINTMENT" && expanded != null) &&
                title.isNotBlank() && priority in 1..5 && day.isNotBlank()) {
                "Invalid note"
            }
            val note = NoteEntity(
                id = id, userId = userId, type = kind, title = title,
                message = item.text("message"), priority = priority,
                author = item.text("author"), day = day
            )
            val fields = item.optional("fields")
            if (kind == "APPOINTMENT") validateAppointment(fields)
            if (fields != null) {
                require(fields.length <= MAX_FIELDS_CHARS) { "Note fields too long" }
                JSONObject(fields) // Reject malformed details before deleting anything.
            }
            val favorite = item.get("favorite") as? Boolean ?: throw IllegalArgumentException("Invalid favorite flag")
            val detail = if (fields != null)
                NoteDetailsEntity(id, fields, favorite)
            else null
            note to detail
        }

        suspend fun replace() = database.withTransaction {
            check(stillActive()) { "Session ended" }
            val account = database.userDao().findById(userId) ?: error("Account unavailable")
            if (account.loginIdKey != loginKey) throw BackupAccountMismatch()
            for (type in types) {
                require(!database.medicineTypeDao().hasSharedName(type.normalizedName)) {
                    "Medicine type conflicts with shared catalog"
                }
            }

            val health = database.healthRecordsDao()
            // Explicit child removal before parent deletion keeps FKs valid.
            if (expanded == null) health.deleteLegacyBackupNotes(userId) else health.deleteOwnedNotes(userId)
            health.deleteOwnedFood(userId)
            health.deleteOwnedPlans(userId)
            health.deleteOwnedWeights(userId)
            database.doctorDao().deleteOwned(userId)
            database.medicineTypeDao().deleteOwned(userId)

            doctors.forEach { database.doctorDao().insert(it) }
            types.forEach { database.medicineTypeDao().insert(it) }
            foods.forEach { health.insertFood(it) }
            plans.forEach { health.savePlan(it) }
            weights.forEach { health.saveWeight(it) }
            notesAndDetails.forEach { (note, details) ->
                health.insertNote(note)
                if (details != null) health.saveDetails(details)
            }
            val removedDoses = expanded?.replace(database, userId).orEmpty()
            check(stillActive()) { "Session changed during restore" }
            removedDoses
        }
        return if (expanded == null) replace() else DesigneeMutationGate.mutex.withLock { replace() }
    }

    private companion object {
        const val FORMAT = "PHMS-MAINTENANCE"
        const val VERSION = 4
        const val MAX_ROWS = 100_000
        const val MAX_BYTES = 32 * 1024 * 1024
        const val MAX_FIELDS_CHARS = 250_000
        val CORE_FIELDS = setOf("format", "version", "ownerId", "ownerLoginKey", "doctors",
            "medicineTypes", "foods", "dailyPlans", "weights", "notes")
        val EXPANDED_FIELDS = setOf("vitalReadings", "vitalLimits", "careRecords", "alerts")
        val LEGACY_NOTE_TYPES = setOf("GENERAL", "RECIPE", "DIET", "ARTICLE")

        fun JSONObject.text(key: String): String = get(key) as? String ?: throw IllegalArgumentException("Invalid backup text")
        fun JSONObject.integer(key: String): Long = when (val value = get(key)) {
            is Int -> value.toLong()
            is Long -> value
            else -> throw IllegalArgumentException("Invalid backup integer")
        }
        fun JSONObject.int(key: String): Int = integer(key).also {
            require(it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) { "Backup integer out of range" }
        }.toInt()

        fun validateAppointment(fields: String?) {
            require(fields != null && fields.length <= MAX_FIELDS_CHARS) { "Missing appointment details" }
            val details = parseBackupJson(fields.toByteArray(Charsets.UTF_8))
            val date = details.opt("Appointment date (YYYY-MM-DD)") as? String
            require(date != null && runCatching { LocalDate.parse(date) }.isSuccess) { "Invalid appointment date" }
            val key = "Appointment time (HH:mm)"
            if (details.has(key)) {
                val time = details.get(key) as? String
                require(time != null && runCatching { LocalTime.parse(time) }.isSuccess) { "Invalid appointment time" }
            }
        }
    }
}
