package com.phms.app.monitoring

import kotlinx.coroutines.runBlocking

/** Fictional, valid destinations (555-01xx numbers and example.test addresses). */
internal val PHONES = listOf("+12025550101", "+12025550102", "+12025550103", "+12025550104")
internal fun emailOf(n: Int) = "designee$n@example.test"

/**
 * Owner-scoped test directory: like a Room query with `WHERE userId = :ownerId`. [contacts] is
 * mutable so a test can revoke or edit a contact between planning and handoff.
 */
internal class FakeDesigneeDirectory(vararg contacts: DesigneeContact) : DesigneeDirectory {
    val contacts = contacts.toMutableList()
    var failing = false

    override suspend fun contactsOf(ownerId: Long): List<DesigneeContact> {
        if (failing) throw MonitoringStorageUnavailable()
        return contacts.filter { it.ownerId == ownerId }
    }

    override suspend fun contact(ownerId: Long, contactId: Long): DesigneeContact? {
        if (failing) throw MonitoringStorageUnavailable()
        return contacts.firstOrNull { it.ownerId == ownerId && it.contactId == contactId }
    }

    fun replace(contactId: Long, change: (DesigneeContact) -> DesigneeContact) {
        val index = contacts.indexOfFirst { it.contactId == contactId }
        contacts[index] = change(contacts[index])
    }
}

/** A contact consented on [sms] / [email] at [consentAt] (null = that channel not allowed). */
internal fun contact(
    owner: Long,
    id: Long,
    sms: Boolean = true,
    email: Boolean = true,
    phone: String? = PHONES[Math.floorMod(id - 1, PHONES.size.toLong()).toInt()],
    address: String? = emailOf(id.toInt()),
    consentAt: Long = 0,
    revokedAt: Long? = null
) = DesigneeContact(owner, id, phone, address, consentAt.takeIf { sms }, consentAt.takeIf { email }, revokedAt)

internal fun authorized(event: MonitoringEvent, vararg contacts: DesigneeContact, cause: MissedDoseCause? = null): AuthorizedDesignees =
    runBlocking { AuthorizedDesignees.resolve(FakeDesigneeDirectory(*contacts), event, missedDoseCause = cause) }

/** [contact] under another name, for fakes whose own `contact` member would shadow it. */
internal fun stored(owner: Long, id: Long) = contact(owner, id)
