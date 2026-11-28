package com.phms.app.monitoring

/**
 * Generic designee message text (demonstration wording; the final text, and whether the user's
 * name or the alert category may appear, are team decisions). The user sends it from their own
 * phone or e-mail account, so it is written in the first person and the recipient knows who it is
 * from without PHMS adding a name.
 *
 * Identical for every event, account and contact, so it reveals nothing about the alert: no alert
 * type, medicine, dosage, measurement, unit, threshold, time, account or database id, and no other
 * contact's details. It never claims that an interaction was clinically verified, and it states
 * that PHMS is not a medical or emergency service. The text is never logged.
 */
internal object DesigneeMessageText {
    const val EMAIL_SUBJECT = "PHMS alert"

    const val SMS_BODY = "PHMS alert: my PHMS health monitoring app has a new alert for me. " +
        "Please check in with me when you can. This message contains no health details."

    const val EMAIL_BODY = "Hello,\n\n" +
        "My PHMS (Personal Health Monitoring System) app has a new alert for me. " +
        "Please check in with me when you can.\n\n" +
        "This message was prepared by PHMS and intentionally contains no health details. " +
        "PHMS is a student demonstration app. It is not a medical service and does not contact emergency services."

    /** The message for a delivery on [channel]; the subject is for e-mail only. */
    fun forChannel(channel: DeliveryChannel): DesigneeMessage = when (channel) {
        DeliveryChannel.DESIGNEE_SMS -> DesigneeMessage(subject = null, body = SMS_BODY)
        DeliveryChannel.DESIGNEE_EMAIL -> DesigneeMessage(subject = EMAIL_SUBJECT, body = EMAIL_BODY)
        DeliveryChannel.LOCAL_NOTIFICATION -> throw IllegalArgumentException("Not a designee channel")
    }
}

internal data class DesigneeMessage(val subject: String?, val body: String)
