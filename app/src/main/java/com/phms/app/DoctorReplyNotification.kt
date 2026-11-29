package com.phms.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.phms.app.session.SessionBinding
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal object DoctorReplyNotification {
    const val CHANNEL_ID = "doctor_replies"
    const val ID = 1
    const val TAG_PREFIX = "phms_simulated_doctor_reply:"
    const val TITLE = "New reply from doctor"
    const val BODY = "A simulated doctor reply is available in Communication."

    private class Notice(val manager: NotificationManagerCompat, val tag: String) {
        lateinit var sessionWatcher: Job
    }

    private val notices = mutableMapOf<Long, Notice>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Synchronized
    fun post(context: Context, replyId: Long, session: SessionBinding): Boolean {
        return try {
            val manager = NotificationManagerCompat.from(context.applicationContext)
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) return false
            if (!manager.areNotificationsEnabled()) return false

            manager.createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName("Doctor replies")
                    .build()
            )
            if (manager.getNotificationChannelCompat(CHANNEL_ID)?.importance == NotificationManagerCompat.IMPORTANCE_NONE) {
                return false
            }

            // Use a unique opaque tag so dismissal can target one notice without exposing a row or account id.
            val notice = Notice(manager, TAG_PREFIX + UUID.randomUUID())
            manager.notify(
                notice.tag, ID,
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_dialog_email)
                    .setContentTitle(TITLE)
                    .setContentText(BODY)
                    .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                    // Bound the lifetime if Android kills PHMS before its session watcher can run.
                    .setTimeoutAfter(10 * 60 * 1000L)
                    .build()
            )
            notices[replyId] = notice
            notice.sessionWatcher = scope.launch {
                session.awaitEnd()
                dismiss(replyId, notice)
            }
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    @Synchronized
    fun dismiss(replyId: Long) {
        notices[replyId]?.let { dismiss(replyId, it) }
    }

    @Synchronized
    private fun dismiss(replyId: Long, notice: Notice) {
        if (notices[replyId] !== notice) return
        notices.remove(replyId)
        notice.sessionWatcher.cancel()
        try {
            notice.manager.cancel(notice.tag, ID)
        } catch (_: RuntimeException) {
            // A temporary notification-service failure does not change the saved reply.
        }
    }
}
