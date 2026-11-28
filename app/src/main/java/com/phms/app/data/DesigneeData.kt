package com.phms.app.data

import android.database.SQLException
import androidx.room.withTransaction
import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.phms.app.monitoring.DeliveryChannel
import com.phms.app.monitoring.DesigneeContact
import com.phms.app.monitoring.DesigneeMutationGate
import com.phms.app.monitoring.SkipCode
import com.phms.app.monitoring.DesigneeDestinations
import com.phms.app.monitoring.DesigneeDirectory
import com.phms.app.monitoring.MonitoringStorageUnavailable
import com.phms.app.phoneNumberError
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionSnapshot
import com.phms.app.validatedPhoneNumber
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/*
 * Designee Delivery Stage 2: emergency contacts (designees) stored as Room v11 `care_records` rows
 * of kind [DesigneeRecords.KIND]. No schema change: the table already has the owner (`userId`,
 * foreign key with cascade on account deletion), an AUTOINCREMENT id (never reused, so a pending
 * `contact:{id}` delivery can never be redirected to a later contact) and free-form `details`.
 * Every Medication and Communication query filters on its own kind, so these rows are invisible to
 * them, and doctors are never designees. See docs/engineering.md, "Designee Delivery Stage 2".
 */

/** One decoded, validated designee contact. Destinations and the name are never logged. */
internal data class StoredDesignee(
    val id: Long,
    val ownerId: Long,
    val name: String,
    val phoneE164: String?,
    val email: String?,
    val smsConsentAt: Long?,
    val emailConsentAt: Long?,
    val revokedAt: Long?,
    val revision: Long,
    val createdAt: Long
) {
    val revoked: Boolean get() = revokedAt != null
    val smsAllowed: Boolean get() = !revoked && smsConsentAt != null
    val emailAllowed: Boolean get() = !revoked && emailConsentAt != null

    fun toContact() = DesigneeContact(ownerId, id, phoneE164, email, smsConsentAt, emailConsentAt, revokedAt)

    override fun toString(): String = "StoredDesignee(id=$id, revision=$revision)"
}

/** What the contacts list shows: a valid contact, or a row that failed validation (never used for delivery). */
internal sealed interface DesigneeEntry {
    val id: Long

    data class Valid(val contact: StoredDesignee) : DesigneeEntry {
        override val id get() = contact.id
    }

    data class Unreadable(override val id: Long) : DesigneeEntry
}

/**
 * Strict, versioned JSON format of a designee row (format 1). The row must be exactly what
 * [encode] produces for its decoded value: any unknown or missing key, wrong type, unsupported
 * version, invalid destination, consent without a destination, inconsistent status or non-canonical
 * text makes it malformed. A malformed row is excluded from the directory (fail closed).
 */
internal object DesigneeRecords {
    const val KIND = "designee"
    /** Fixed: the contact's name is in the details, so no name sits in a generic column. */
    const val TITLE = "Emergency contact"
    const val ACTIVE = "Active"
    const val REVOKED = "Revoked"
    const val FORMAT = 1
    private val KEYS = setOf("v", "name", "phone", "email", "smsConsentAt", "emailConsentAt", "revokedAt", "revision")

    fun status(revokedAt: Long?) = if (revokedAt == null) ACTIVE else REVOKED

    fun encode(c: StoredDesignee): String = JSONObject()
        .put("v", FORMAT)
        .put("name", c.name)
        .put("phone", c.phoneE164 ?: JSONObject.NULL)
        .put("email", c.email ?: JSONObject.NULL)
        .put("smsConsentAt", c.smsConsentAt ?: JSONObject.NULL)
        .put("emailConsentAt", c.emailConsentAt ?: JSONObject.NULL)
        .put("revokedAt", c.revokedAt ?: JSONObject.NULL)
        .put("revision", c.revision)
        .toString()

    fun row(c: StoredDesignee) = CareRecord(id = c.id, userId = c.ownerId, kind = KIND, title = TITLE, details = encode(c),
        status = status(c.revokedAt), created = c.createdAt)

    fun decode(row: CareRecord): StoredDesignee? = try {
        require(row.kind == KIND && row.title == TITLE && row.id > 0 && row.userId > 0)
        val json = JSONObject(row.details)
        require(json.keys().asSequence().toSet() == KEYS)
        require(json.get("v") == FORMAT)
        val name = json.get("name") as String
        val phone = optString(json, "phone")
        val email = optString(json, "email")
        val contact = StoredDesignee(
            id = row.id, ownerId = row.userId, name = name, phoneE164 = phone, email = email,
            smsConsentAt = optTime(json, "smsConsentAt"), emailConsentAt = optTime(json, "emailConsentAt"),
            revokedAt = optTime(json, "revokedAt"), revision = requireNotNull(time(json.get("revision"))), createdAt = row.created
        )
        require(DesigneeValidation.nameError(name) == null && name == name.trim())
        require(phone != null || email != null)
        require(phone == null || DesigneeDestinations.sms(phone) == phone)
        require(email == null || DesigneeDestinations.email(email) == email)
        require(contact.smsConsentAt == null || phone != null)
        require(contact.emailConsentAt == null || email != null)
        require(contact.revokedAt == null || (contact.smsConsentAt == null && contact.emailConsentAt == null))
        require(row.status == status(contact.revokedAt))
        require(encode(contact) == row.details) // Canonical form only.
        contact
    } catch (_: Exception) {
        null // org.json, cast and validation failures all mean "malformed".
    }

    private fun optString(json: JSONObject, key: String): String? = when (val v = json.get(key)) {
        JSONObject.NULL -> null
        is String -> v
        else -> throw IllegalArgumentException("Not a string")
    }

    private fun optTime(json: JSONObject, key: String): Long? = when (val v = json.get(key)) {
        JSONObject.NULL -> null
        else -> requireNotNull(time(v))
    }

    private fun time(v: Any?): Long? = when (v) {
        is Int -> v.toLong()
        is Long -> v
        else -> null
    }?.takeIf { it >= 0 }

    /** The region and national number to show in the phone field when editing [e164]. */
    fun phoneFields(e164: String): Pair<String, String>? = try {
        val phones = PhoneNumberUtil.getInstance()
        val number = phones.parse(e164, "ZZ")
        val region = phones.getRegionCodeForNumber(number) ?: return null
        region to phones.format(number, PhoneNumberUtil.PhoneNumberFormat.NATIONAL)
    } catch (_: NumberParseException) {
        null
    }
}

/** What the owner entered. [smsConsent] / [emailConsent]: the owner confirms this person agreed (PHMS does not verify it). */
internal data class DesigneeInput(
    val name: String,
    val phone: String,
    val phoneRegion: String,
    val email: String,
    val smsConsent: Boolean,
    val emailConsent: Boolean
) {
    override fun toString(): String = "DesigneeInput(sms=$smsConsent, email=$emailConsent)"
}

/** The validated, canonical form of a [DesigneeInput]. */
internal data class ValidDesignee(val name: String, val phoneE164: String?, val email: String?, val smsConsent: Boolean, val emailConsent: Boolean) {
    override fun toString(): String = "ValidDesignee"
}

/** Field errors, shown next to their fields. Pure (no Android or JSON), so it is unit-tested on the JVM. */
internal data class DesigneeErrors(
    val name: String? = null,
    val contact: String? = null,
    val phone: String? = null,
    val email: String? = null,
    val smsConsent: String? = null,
    val emailConsent: String? = null
) {
    val isEmpty: Boolean get() = listOf(name, contact, phone, email, smsConsent, emailConsent).all { it == null }
}

internal object DesigneeValidation {
    const val MAX_NAME_LENGTH = 80
    const val MAX_CONTACTS = 20
    const val NAME_REQUIRED = "Enter the contact's name"
    const val NAME_TOO_LONG = "Use 80 characters or fewer"
    const val NAME_INVALID = "Use letters, numbers, spaces and punctuation only"
    const val CONTACT_REQUIRED = "Enter a phone number or email address"
    const val PHONE_EXTENSION = "Text messages cannot go to a number with an extension"
    const val EMAIL_INVALID = "Enter a valid email address"
    const val SMS_NEEDS_PHONE = "Add a valid phone number to allow text messages"
    const val EMAIL_NEEDS_ADDRESS = "Add a valid email address to allow email"

    fun nameError(name: String): String? {
        val value = name.trim()
        return when {
            value.isEmpty() -> NAME_REQUIRED
            value.length > MAX_NAME_LENGTH -> NAME_TOO_LONG
            value.any { it.isISOControl() } -> NAME_INVALID
            else -> null
        }
    }

    /** Either the canonical contact or the field errors; nothing is stored unless every check passes. */
    fun validate(input: DesigneeInput): Pair<ValidDesignee?, DesigneeErrors> {
        val nameError = nameError(input.name)
        val phoneText = input.phone.trim()
        val emailText = input.email.trim()
        val parsed = if (phoneText.isEmpty()) null else validatedPhoneNumber(phoneText, input.phoneRegion)
        val phoneError = when {
            phoneText.isEmpty() -> null
            parsed == null -> phoneNumberError(phoneText, input.phoneRegion) ?: com.phms.app.INVALID_PHONE_MESSAGE
            parsed.extension != null -> PHONE_EXTENSION
            else -> null
        }
        val phone = parsed?.takeIf { phoneError == null }?.e164?.let(DesigneeDestinations::sms)
        val email = if (emailText.isEmpty()) null else DesigneeDestinations.email(emailText)
        val errors = DesigneeErrors(
            name = nameError,
            contact = CONTACT_REQUIRED.takeIf { phoneText.isEmpty() && emailText.isEmpty() },
            phone = phoneError ?: com.phms.app.INVALID_PHONE_MESSAGE.takeIf { phoneText.isNotEmpty() && phone == null },
            email = EMAIL_INVALID.takeIf { emailText.isNotEmpty() && email == null },
            smsConsent = SMS_NEEDS_PHONE.takeIf { input.smsConsent && phone == null },
            emailConsent = EMAIL_NEEDS_ADDRESS.takeIf { input.emailConsent && email == null }
        )
        if (!errors.isEmpty) return null to errors
        return ValidDesignee(input.name.trim(), phone, email, input.smsConsent, input.emailConsent) to errors
    }

    /**
     * Consent time for one channel after an add or edit at [now]. Unchecked: none. Checked: the
     * existing time is kept only if the destination is unchanged and the contact was not revoked;
     * otherwise consent starts at [now], so deliveries created before it are never handed to the
     * new or restored address (no backfill).
     */
    fun consentAt(checked: Boolean, previousAt: Long?, sameDestination: Boolean, wasRevoked: Boolean, now: Long): Long? = when {
        !checked -> null
        previousAt != null && sameDestination && !wasRevoked -> previousAt
        else -> now
    }
}

/**
 * The Monitoring [DesigneeDirectory] over `care_records`. Owner-scoped by query (`userId` and
 * kind), with no session: it serves both the recording transaction and the handoff re-check, and
 * always uses the alert's persisted owner. Malformed rows are excluded. SQLite failures are
 * reported as [MonitoringStorageUnavailable].
 */
internal class RoomDesigneeDirectory(database: PhmsDatabase) : DesigneeDirectory {
    private val dao = database.careDao()

    override suspend fun contactsOf(ownerId: Long): List<DesigneeContact> = storage {
        dao.designees(ownerId).mapNotNull(DesigneeRecords::decode).filter { it.ownerId == ownerId }.map { it.toContact() }
    }

    override suspend fun contact(ownerId: Long, contactId: Long): DesigneeContact? = storage {
        dao.designee(contactId, ownerId)?.let(DesigneeRecords::decode)?.takeIf { it.ownerId == ownerId && it.id == contactId }?.toContact()
    }

    private inline fun <T> storage(block: () -> T): T = try {
        block()
    } catch (failure: SQLException) {
        throw MonitoringStorageUnavailable(failure)
    }
}

/**
 * Emergency-contact management for the signed-in owner (Designee Delivery Stage 2). Bound to one
 * login ([SessionBinding]): reads are session-tagged snapshots, and every write checks the session
 * before and at the end of its transaction (the authorization point; a failed check rolls the write
 * back and throws). All writes are owner-scoped compare-and-sets on the contact's stored text, with
 * a revision the screen must echo back, so a concurrent edit is reported as [Result.Changed].
 */
internal class DesigneeRepository(
    private val database: PhmsDatabase,
    private val session: SessionBinding,
    /** Shared with the handoff processor: a contact change never commits mid-handoff ([DesigneeMutationGate]). */
    private val gate: Mutex = DesigneeMutationGate.mutex,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    val userId: Long get() = session.userId
    private val dao = database.careDao()
    private val deliveries = AlertDeliveryStore(database)

    sealed interface Result {
        data class Saved(val contact: StoredDesignee) : Result
        data class Invalid(val errors: DesigneeErrors) : Result
        /** Another of this owner's contacts already has this phone number or email address. */
        data object Duplicate : Result
        data object TooMany : Result
        /** Changed or deleted since it was shown; nothing was written. */
        data object Changed : Result
        data object NotFound : Result
    }

    fun isSessionCurrent(): Boolean = session.isCurrent()

    fun newDisplay(): com.phms.app.session.SessionDisplay<List<DesigneeEntry>> = com.phms.app.session.SessionDisplay(session, emptyList())

    fun observeContacts(): Flow<SessionSnapshot<List<DesigneeEntry>>> = session.observe(
        dao.observeDesignees(userId).map { rows ->
            rows.filter { it.userId == userId }.map { row -> DesigneeRecords.decode(row)?.let { DesigneeEntry.Valid(it) } ?: DesigneeEntry.Unreadable(row.id) }
        }
    )

    suspend fun add(input: DesigneeInput): Result {
        val (valid, errors) = DesigneeValidation.validate(input)
        if (valid == null) return Result.Invalid(errors)
        return authorizedWrite {
            val existing = dao.designees(userId)
            if (existing.size >= DesigneeValidation.MAX_CONTACTS) return@authorizedWrite Result.TooMany
            if (duplicates(existing, valid, exceptId = null)) return@authorizedWrite Result.Duplicate
            val now = nowMillis()
            val draft = StoredDesignee(0, userId, valid.name, valid.phoneE164, valid.email,
                if (valid.smsConsent) now else null, if (valid.emailConsent) now else null, null, revision = 0, createdAt = now)
            val row = DesigneeRecords.row(draft)
            Result.Saved(draft.copy(id = dao.insert(row)))
        }
    }

    /**
     * Edits contact [id] last shown at [expectedRevision]. A channel's consent is kept only while
     * its destination is unchanged; a new address, or restoring a revoked contact by checking a
     * channel, needs the owner's confirmation again and starts consent now. A revoked contact
     * edited without any consent stays revoked.
     */
    suspend fun edit(id: Long, expectedRevision: Long, input: DesigneeInput): Result {
        val (valid, errors) = DesigneeValidation.validate(input)
        if (valid == null) return Result.Invalid(errors)
        return authorizedWrite {
            val row = dao.designee(id, userId) ?: return@authorizedWrite Result.NotFound
            val current = DesigneeRecords.decode(row) ?: return@authorizedWrite Result.Changed
            if (current.revision != expectedRevision) return@authorizedWrite Result.Changed
            if (duplicates(dao.designees(userId), valid, exceptId = id)) return@authorizedWrite Result.Duplicate
            val now = nowMillis()
            val sms = DesigneeValidation.consentAt(valid.smsConsent, current.smsConsentAt, valid.phoneE164 == current.phoneE164, current.revoked, now)
            val email = DesigneeValidation.consentAt(valid.emailConsent, current.emailConsentAt, valid.email == current.email, current.revoked, now)
            val revokedAt = if (current.revoked && sms == null && email == null) current.revokedAt else null
            val next = current.copy(name = valid.name, phoneE164 = valid.phoneE164, email = valid.email,
                smsConsentAt = sms, emailConsentAt = email, revokedAt = revokedAt, revision = current.revision + 1)
            save(row, next).also { if (it is Result.Saved) invalidateChanged(current, next, now) }
        }
    }

    /** Revokes contact [id]: no channel is allowed and every pending handoff to it is skipped. Kept until deleted. */
    suspend fun revoke(id: Long, expectedRevision: Long): Result = authorizedWrite {
        val row = dao.designee(id, userId) ?: return@authorizedWrite Result.NotFound
        val current = DesigneeRecords.decode(row) ?: return@authorizedWrite Result.Changed
        if (current.revision != expectedRevision) return@authorizedWrite Result.Changed
        if (current.revoked) return@authorizedWrite Result.Saved(current)
        val now = nowMillis()
        val next = current.copy(smsConsentAt = null, emailConsentAt = null, revokedAt = now, revision = current.revision + 1)
        save(row, next).also { if (it is Result.Saved) invalidateChanged(current, next, now) }
    }

    /**
     * Deletes contact [id] (also an unreadable one). Its id is never reused, so pending handoffs
     * to it are skipped as not authorized. Returns false if it was already gone.
     */
    suspend fun delete(id: Long): Boolean = authorizedWrite {
        val deleted = dao.deleteDesignee(id, userId) == 1
        if (deleted) {
            val now = nowMillis()
            for (channel in DESIGNEE_CHANNELS) deliveries.invalidateDesignee(userId, id, channel, SkipCode.DESIGNEE_NOT_AUTHORIZED, now)
        }
        deleted
    }

    /**
     * Designee Stage 3: in the contact change's own transaction, finalizes the contact's outstanding
     * deliveries on every channel whose destination, consent or authorization changed, so an earlier
     * alert can never be handed to a new address, a restored contact or a re-given consent, whatever
     * the clock says. A rename alone changes no channel and invalidates nothing.
     */
    private suspend fun invalidateChanged(before: StoredDesignee, after: StoredDesignee, now: Long) {
        val revocationChanged = before.revokedAt != after.revokedAt
        if (revocationChanged || before.phoneE164 != after.phoneE164 || before.smsConsentAt != after.smsConsentAt) {
            deliveries.invalidateDesignee(userId, before.id, DeliveryChannel.DESIGNEE_SMS, SkipCode.DESIGNEE_OPTED_OUT, now)
        }
        if (revocationChanged || before.email != after.email || before.emailConsentAt != after.emailConsentAt) {
            deliveries.invalidateDesignee(userId, before.id, DeliveryChannel.DESIGNEE_EMAIL, SkipCode.DESIGNEE_OPTED_OUT, now)
        }
    }

    private suspend fun save(row: CareRecord, next: StoredDesignee): Result {
        val encoded = DesigneeRecords.encode(next)
        val changed = dao.updateDesignee(row.id, userId, row.details, row.status, encoded, DesigneeRecords.status(next.revokedAt))
        return if (changed == 1) Result.Saved(next) else Result.Changed
    }

    /** Same phone number, or the same email address ignoring case, on another of this owner's contacts (unreadable rows ignored). */
    private fun duplicates(rows: List<CareRecord>, valid: ValidDesignee, exceptId: Long?): Boolean =
        rows.mapNotNull(DesigneeRecords::decode).filter { it.id != exceptId }.any { other ->
            (valid.phoneE164 != null && other.phoneE164 == valid.phoneE164) ||
                (valid.email != null && other.email?.equals(valid.email, ignoreCase = true) == true)
        }

    private suspend fun <T> authorizedWrite(write: suspend () -> T): T = gate.withLock {
        session.requireCurrent()
        database.withTransaction {
            session.requireCurrent()
            val result = write()
            session.requireCurrent() // Throwing here rolls the write (and its invalidations) back.
            result
        }
    }

    private companion object {
        val DESIGNEE_CHANNELS = DeliveryChannel.entries.filter { it.reachesDesignee }
    }
}
