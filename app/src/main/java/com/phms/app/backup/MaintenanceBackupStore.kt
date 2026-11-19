package com.phms.app.backup

import androidx.room.withTransaction
import com.phms.app.data.DoctorEntity
import com.phms.app.data.MedicineTypeEntity
import com.phms.app.data.PhmsDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Internal, partial DM-004/005 snapshot format for the *currently integrated* schema.
 * No credentials or verifier material enters the payload. Not a cloud backup feature.
 * Must be extended and versioned when the team adds its other health-record entities.
 */
internal class MaintenanceBackupStore(private val database: PhmsDatabase) {
    suspend fun capture(userId: Long, stillActive: () -> Boolean): ByteArray =
        database.withTransaction {
            require(stillActive()) { "Session changed" }
            val account = database.userDao().findById(userId) ?: error("Missing account")
            val doctors = database.doctorDao().listForUser(userId)
            val types = database.medicineTypeDao().listOwnedEntities(userId)
            require(stillActive()) { "Session changed" }
            val json = JSONObject()
                .put("format", "PHMS-MAINTENANCE")
                .put("version", 1)
                .put("ownerId", userId)
                .put("ownerLoginKey", account.loginIdKey)
                .put("doctors", JSONArray().apply {
                    doctors.forEach { doctor ->
                        put(JSONObject()
                            .put("id", doctor.id)
                            .put("name", doctor.name)
                            .put("specialty", doctor.specialty)
                            .put("phone", doctor.phone)
                            .put("email", doctor.email)
                            .put("phoneRegion", doctor.phoneRegion)
                            .put("phoneDialingCode", doctor.phoneDialingCode)
                            .put("phoneExtension", doctor.phoneExtension))
                    }
                })
                .put("medicineTypes", JSONArray().apply {
                    types.forEach { type ->
                        put(JSONObject()
                            .put("id", type.id)
                            .put("name", type.name)
                            .put("normalizedName", type.normalizedName))
                    }
                })
            json.toString().toByteArray(Charsets.UTF_8)
        }

    /**
     * Caller MUST decrypt and authenticate the envelope before invoking this.
     * This method validates all decoded rows, then replaces only the intended
     * user's deployed doctor and private medicine type rows in one transaction.
     * Any constraint failure rolls back both deletions and insertions.
     */
    suspend fun restore(userId: Long, plaintext: ByteArray, stillActive: () -> Boolean) {
        require(plaintext.size <= MAX_JSON_BYTES) { "Backup too large" }
        val json = JSONObject(plaintext.toString(Charsets.UTF_8))
        require(json.getString("format") == "PHMS-MAINTENANCE") { "Unknown backup schema" }
        require(json.getInt("version") == 1) { "Unsupported backup schema version" }
        require(json.getLong("ownerId") == userId) { "Account ID does not match" }
        val loginKey = json.getString("ownerLoginKey")
        val doctorsJson = json.getJSONArray("doctors")
        val typesJson = json.getJSONArray("medicineTypes")
        require(doctorsJson.length() <= MAX_RECORDS && typesJson.length() <= MAX_RECORDS)
        val doctorIds = mutableSetOf<Long>()
        val doctors = (0 until doctorsJson.length()).map { index ->
            val item = doctorsJson.getJSONObject(index)
            val id = item.getLong("id")
            require(id > 0 && doctorIds.add(id)) { "Duplicate or invalid doctor ID" }
            val name = item.getString("name")
            require(name.isNotBlank()) { "Doctor name required" }
            val phone = item.optionalString("phone")
            val email = item.optionalString("email")
            require(!phone.isNullOrBlank() || !email.isNullOrBlank()) { "Doctor contact required" }
            DoctorEntity(
                id = id, userId = userId, name = name,
                specialty = item.optionalString("specialty"), phone = phone, email = email,
                phoneRegion = item.optionalString("phoneRegion"),
                phoneDialingCode = item.optionalString("phoneDialingCode"),
                phoneExtension = item.optionalString("phoneExtension")
            )
        }
        val typeIds = mutableSetOf<Long>()
        val typeNames = mutableSetOf<String>()
        val types = (0 until typesJson.length()).map { index ->
            val item = typesJson.getJSONObject(index)
            val id = item.getLong("id")
            val name = item.getString("name")
            val normalized = name.trim().lowercase(Locale.ROOT)
            require(id > 0 && typeIds.add(id) && name.isNotBlank() &&
                normalized == item.getString("normalizedName") && typeNames.add(normalized)
            ) { "Invalid or duplicate medicine type" }
            MedicineTypeEntity(id = id, userId = userId, name = name, normalizedName = normalized)
        }
        database.withTransaction {
            require(stillActive()) { "Session changed" }
            val account = database.userDao().findById(userId) ?: error("Account unavailable")
            require(account.loginIdKey == loginKey) { "Account identity mismatch" }
            // Existing shared starter names cannot be shadowed by restored private rows.
            for (type in types) {
                val existsInSharedCatalog = database.medicineTypeDao()
                    .hasSharedName(type.normalizedName)
                require(!existsInSharedCatalog) { "Medicine type conflicts with shared catalog" }
            }
            database.doctorDao().deleteOwned(userId)
            database.medicineTypeDao().deleteOwned(userId)
            doctors.forEach { database.doctorDao().insert(it) }
            types.forEach { database.medicineTypeDao().insert(it) }
            require(stillActive()) { "Session changed during restore" }
        }
    }

    private fun JSONObject.optionalString(name: String): String? =
        if (isNull(name)) null else getString(name)

    private companion object {
        const val MAX_RECORDS = 100_000
        const val MAX_JSON_BYTES = 32 * 1024 * 1024
    }
}
