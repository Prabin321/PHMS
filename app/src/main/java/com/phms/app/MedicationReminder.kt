package com.phms.app

import android.app.*
import android.content.*
import android.net.Uri
import android.os.Build
import androidx.room.withTransaction
import com.phms.app.data.*
import com.phms.app.monitoring.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.*

// Schedule metadata is stored in the existing care_records details column.
internal data class ReminderSchedule(val dosage: String, val frequency: String, val time: LocalTime, val start: LocalDate, val end: LocalDate) {
    fun encode() = JSONObject().put("dosage", dosage).put("frequency", frequency).put("time", time.toString()).put("start", start.toString()).put("end", end.toString()).toString()
    fun at(date: LocalDate): Long = date.atTime(time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    fun first(now: Long): Long? {
        var date = maxOf(start, Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate())
        if (at(date) <= now) date = date.plusDays(1)
        return if (date <= end) at(date) else null
    }
    fun next(previous: Long, now: Long): Long? = if (frequency == "Once") null else first(maxOf(previous, now))
    companion object {
        fun decode(text: String): ReminderSchedule? = runCatching { val j = JSONObject(text); ReminderSchedule(j.getString("dosage"), j.getString("frequency"), LocalTime.parse(j.getString("time")), LocalDate.parse(j.getString("start")), LocalDate.parse(j.getString("end"))) }.getOrNull()
    }
}

internal object MedicationReminders {
    private const val CHANNEL = "medication_reminders"
    private const val RETRY = 60_000L // Short interval for emulator acceptance testing.
    private fun pending(context: Context, record: CareRecord, attempt: Int): PendingIntent {
        val intent = Intent(context, MedicationReminderReceiver::class.java).setData(Uri.parse("phms://reminder/${record.userId}/${record.id}")).putExtra("id", record.id).putExtra("user", record.userId).putExtra("attempt", attempt)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
    fun schedule(context: Context, record: CareRecord, at: Long = record.created, attempt: Int = 1) {
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(context, record, attempt))
    }
    fun cancel(context: Context, record: CareRecord) {
        context.getSystemService(AlarmManager::class.java).cancel(pending(context, record, 1))
        context.getSystemService(NotificationManager::class.java).cancel("dose:${record.id}", 1)
    }
    suspend fun finish(context: Context, db: PhmsDatabase, record: CareRecord, status: String) {
        var next: CareRecord? = null
        val changed = db.withTransaction {
            if (db.careDao().status(record.id, record.userId, status) != 1) return@withTransaction false
            if (status.startsWith("Taken")) db.careDao().recordAcknowledgement(record.id, record.userId, System.currentTimeMillis())
            if (status.startsWith("Missed")) {
                val now = System.currentTimeMillis()
                val event = MonitoringEvent.MissedDose(record.userId, record.id, record.created, now)
                val plan = EventDeliveryPlan.forEvent(event, AuthorizedDesignees.none(record.userId))
                val monitor = db.monitoringDao()
                val alertId = monitor.insertAlert(MonitoringRowMapper.alertEntity(event))
                if (alertId != -1L) monitor.insertDeliveries(DeliveryRules.initialRecords(plan).map { MonitoringRowMapper.deliveryEntity(alertId, it.identity, it.state) })
            }
            ReminderSchedule.decode(record.details)?.next(record.created, System.currentTimeMillis())?.let { at ->
                val newRecord = record.copy(id = 0, created = at, status = "Recorded")
                next = newRecord.copy(id = db.careDao().insert(newRecord))
            }
            true
        }
        if (changed) { cancel(context, record); next?.let { schedule(context, it) } }
    }
    suspend fun fire(context: Context, id: Long, userId: Long, attempt: Int) {
        val db = PhmsDatabase.get(context)
        val record = db.careDao().find(id, userId) ?: return
        if (record.status != "Recorded" || ReminderSchedule.decode(record.details) == null) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Medication reminders", NotificationManager.IMPORTANCE_HIGH))
        // No missed status if notifications are disabled; the record remains available for manual review.
        if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(CHANNEL).importance == NotificationManager.IMPORTANCE_NONE) return
        if (attempt > 5) { finish(context, db, record, "Missed (unacknowledged)"); return }
        val user = db.userDao().findById(userId) ?: return
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("PHMS reminder: ${user.firstName}").setContentText("Open PHMS to review your scheduled record ($attempt/5).").setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build()
        manager.notify("dose:$id", 1, notification)
        schedule(context, record, System.currentTimeMillis() + RETRY, attempt + 1)
    }
}

class MedicationReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
                    PhmsDatabase.get(context).careDao().pending().filter { ReminderSchedule.decode(it.details) != null }.forEach { MedicationReminders.schedule(context, it, maxOf(it.created, System.currentTimeMillis())) }
                } else MedicationReminders.fire(context, intent.getLongExtra("id", -1), intent.getLongExtra("user", -1), intent.getIntExtra("attempt", 1))
            } finally { result.finish() }
        }
    }
}
