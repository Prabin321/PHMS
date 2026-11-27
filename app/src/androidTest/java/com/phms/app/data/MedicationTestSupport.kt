package com.phms.app.data

/**
 * Test helper: schedules a dose through the real MED-002 path (review, then save), acknowledging
 * any demonstration warning the way the screen's "Verify and save" does. Fails if it was not saved.
 */
internal suspend fun MedicationRepository.scheduleAcknowledged(
    name: String, schedule: ReminderSchedule, firstAt: Long, nowMillis: Long = System.currentTimeMillis()
): CareRecord {
    val review = reviewInteractions(name)
    val result = scheduleDose(name, schedule, firstAt, review, acknowledged = true, nowMillis = nowMillis)
    return (result as? MedicationRepository.ScheduleResult.Scheduled)?.dose ?: error("Not scheduled: $result")
}
