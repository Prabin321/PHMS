package com.phms.app.monitoring

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.phms.app.MainActivity
import com.phms.app.data.OwnerNotificationProcessor
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import com.phms.app.data.VitalSignsRepository
import com.phms.app.data.newInMemoryPhmsDatabase
import com.phms.app.data.testUser
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.vitals.VitalAlertHandoff
import com.phms.app.vitals.VitalReadingInput
import com.phms.app.vitals.VitalSignsService
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Monitoring Phase 2C on the device: the real NotificationManager post (privacy and lossless
 * identity), settings handling, resume recovery wired through MainActivity, WorkManager executing
 * the real requests, and taps that never bypass the session. Worker logic runs on in-memory
 * databases; the MainActivity tests use the app's own test install database and remove their accounts.
 */
@RunWith(AndroidJUnit4::class)
class OwnerNotifierAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    private class Settings(val permission: Boolean = true, val app: Boolean = true, val importance: Int? = 3) : NotificationSettings {
        override val sdkInt = Build.VERSION.SDK_INT
        override fun permissionGranted() = permission
        override fun appNotificationsEnabled() = app
        override fun channelImportance() = importance
    }

    private fun grantPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun shown(deliveryId: Long): StatusBarNotification? {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            manager.activeNotifications.firstOrNull { it.tag == OwnerNotifications.tag(deliveryId) }?.let { return it }
            Thread.sleep(50)
        }
        return null
    }

    private fun waitGone(notifier: OwnerNotifier, deliveryId: Long) {
        val deadline = System.currentTimeMillis() + 5_000
        while (deliveryId in notifier.activeDeliveryIds() && System.currentTimeMillis() < deadline) Thread.sleep(50)
    }

    @Test
    fun aPostedNotificationIsGenericImmutableAndCarriesNoHealthDataOrIdentifiers() {
        grantPermission()
        val notifier = AndroidOwnerNotifier(context)
        assumeTrue(notifier.availability() == NotificationAvailability.AVAILABLE)
        val id = 9_000_000_001L
        try {
            assertEquals(PostResult.Posted, notifier.post(id))
            val sbn = checkNotNull(shown(id))
            val posted = sbn.notification
            assertEquals(OwnerNotifications.NOTIFICATION_ID, sbn.id)
            assertEquals("phms-monitoring:$id", sbn.tag) // Only the opaque delivery id; no owner or health data.
            assertEquals(MonitoringNotificationText.CHANNEL_ID, posted.channelId)
            assertEquals(MonitoringNotificationText.TITLE, posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals(MonitoringNotificationText.BODY, posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
            assertEquals(MonitoringNotificationText.BODY, posted.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertTrue(posted.contentIntent.isImmutable)
            val visible = listOfNotNull(
                posted.extras.getCharSequence(Notification.EXTRA_TITLE), posted.extras.getCharSequence(Notification.EXTRA_TEXT),
                posted.extras.getCharSequence(Notification.EXTRA_SUB_TEXT), posted.extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
                posted.tickerText
            ).joinToString(" ").lowercase()
            assertFalse(visible.any { it.isDigit() })
            for (word in listOf("bpm", "mmhg", "mg/dl", "heart", "glucose", "pressure", "cholesterol", "limit", "medic", "dose", "contact")) {
                assertFalse(word, visible.contains(word))
            }
            assertEquals(OwnerNotifications.CHANNEL_NAME, manager.getNotificationChannel(MonitoringNotificationText.CHANNEL_ID).name.toString())
        } finally {
            notifier.cancel(id)
        }
        waitGone(notifier, id)
        assertFalse(id in notifier.activeDeliveryIds())
    }

    @Test
    fun deliveryIdsOneAndAboveIntMaxValueAreDistinctRealNotificationsAcrossARestart() {
        grantPermission()
        val notifier = AndroidOwnerNotifier(context)
        assumeTrue(notifier.availability() == NotificationAvailability.AVAILABLE)
        val small = 1L
        val big = Int.MAX_VALUE.toLong() + 1 // Narrowed to Int this would have become 1 again.
        try {
            assertEquals(PostResult.Posted, notifier.post(small))
            assertEquals(PostResult.Posted, notifier.post(big))
            checkNotNull(shown(small)); checkNotNull(shown(big))
            val restarted = AndroidOwnerNotifier(context) // A new process reads the same identities from Android.
            assertTrue(restarted.activeDeliveryIds().containsAll(setOf(small, big)))
            restarted.cancel(small)
            waitGone(restarted, small)
            assertEquals(true, big in restarted.activeDeliveryIds()) // Cancelling one never touches the other.
            assertFalse(small in restarted.activeDeliveryIds())
        } finally {
            notifier.cancel(small)
            notifier.cancel(big)
        }
    }

    @Test
    fun deniedDisabledAndBlockedSettingsNeverPost() {
        val cases = mapOf(
            Settings(permission = false) to (if (Build.VERSION.SDK_INT >= 33) NotificationAvailability.PERMISSION_DENIED else NotificationAvailability.AVAILABLE),
            Settings(app = false) to NotificationAvailability.APP_NOTIFICATIONS_OFF,
            Settings(importance = NotificationAvailability.IMPORTANCE_NONE) to NotificationAvailability.CHANNEL_BLOCKED
        )
        for ((settings, expected) in cases) {
            val notifier = AndroidOwnerNotifier(context, settings)
            assertEquals(expected, notifier.availability())
            if (expected == NotificationAvailability.AVAILABLE) continue
            val id = 9_000_000_002L
            assertEquals(PostResult.Blocked, notifier.post(id))
            Thread.sleep(300)
            assertFalse(id in AndroidOwnerNotifier(context).activeDeliveryIds())
        }
    }

    // ---- Recovery and WorkManager ----

    private class Recording(var availability: NotificationAvailability = NotificationAvailability.AVAILABLE) : OwnerNotifier {
        val posts = mutableListOf<Long>()
        override fun availability() = availability
        override fun post(deliveryId: Long): PostResult { posts += deliveryId; return PostResult.Posted }
        override fun activeDeliveryIds() = posts.toSet()
        override fun cancel(deliveryId: Long) { posts -= deliveryId }
    }

    /** Requests stay pending (workers hold) and nothing touches phms.db: see [HoldingWorkManager]. */
    private fun pausedWorkManager(): WorkManager = HoldingWorkManager.install(context)

    private fun WorkManager.pending(name: String) =
        getWorkInfosForUniqueWork(name).get(5, TimeUnit.SECONDS).filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }

    @Test
    fun resumeRecoveryWakesOnlyWhenNotificationsAreAvailableAndWorkIsWaiting() = runBlocking<Unit> {
        val work = pausedWorkManager()
        val blocked = Recording(NotificationAvailability.PERMISSION_DENIED)
        assertFalse(MonitoringWork.resumeIfAllowed(context, blocked) { true }) // Blocked: no wake, no loop.
        assertTrue(work.pending(MonitoringWork.WAKE).isEmpty())
        assertFalse(MonitoringWork.resumeIfAllowed(context, Recording()) { false }) // Nothing waiting: no run.
        assertTrue(work.pending(MonitoringWork.WAKE).isEmpty())
        assertTrue(MonitoringWork.resumeIfAllowed(context, Recording()) { true }) // Back from settings with permission.
        assertTrue(MonitoringWork.resumeIfAllowed(context, Recording()) { true })
        assertEquals(1, work.pending(MonitoringWork.WAKE).size) // Coalesced.
        work.cancelUniqueWork(MonitoringWork.WAKE).result.get(5, TimeUnit.SECONDS)
        val showing = Recording(NotificationAvailability.CHANNEL_BLOCKED).apply { posts += 7L }
        assertTrue(MonitoringWork.resumeIfAllowed(context, showing) { false }) // Cleanup still runs while blocked.
    }

    private fun register(prefix: String): Pair<Long, String> = runBlocking {
        val identifier = prefix + UUID.randomUUID().toString().replace("-", "").take(10)
        val id = (UserRepository(PhmsDatabase.get(context).userDao()).register(
            RegistrationInput("Notify", "Tester", identifier, "$identifier@example.test", "US", "+1",
                "202-555-0101", "Health1!", "What is your birth city?", "Test city")
        ) as RegistrationResult.Success).accountId
        id to identifier
    }

    private fun recordOutOfLimit(database: PhmsDatabase, owner: Long) = runBlocking {
        val session = SessionManager { 0L }.also { it.login(owner) }
        VitalSignsService(VitalSignsRepository(database, checkNotNull(SessionBinding.of(session, owner))), VitalAlertHandoff.NoDeliveryWorker)
            .record(VitalReadingInput("HEART_RATE", "150", "", "bpm", "2026-11-26", "07:00"))
        session.logout()
    }

    @Test
    fun mainActivityRegistersPeriodicWorkAndEveryResumeRequestsRecovery() {
        grantPermission()
        assumeTrue(AndroidOwnerNotifier(context).availability() == NotificationAvailability.AVAILABLE)
        val work = pausedWorkManager()
        val database = PhmsDatabase.get(context)
        val (owner, _) = register("Resume")
        try {
            recordOutOfLimit(database, owner) // A waiting owner delivery, created without any wake-up.
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitFor({ listOf(MonitoringWork.PERIODIC, MonitoringWork.WAKE).joinToString { n -> n + "=" + work.getWorkInfosForUniqueWork(n).get().map { it.state } } }) {
                    work.pending(MonitoringWork.PERIODIC).size == 1 && work.pending(MonitoringWork.WAKE).size == 1
                }
                work.cancelUniqueWork(MonitoringWork.WAKE).result.get(5, TimeUnit.SECONDS)
                // Leaving and returning (e.g. from Android notification settings) requests recovery again.
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                waitFor { work.pending(MonitoringWork.WAKE).size == 1 }
                assertEquals(1, work.pending(MonitoringWork.PERIODIC).size) // Still exactly one periodic registration.
            }
        } finally {
            database.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id = ?", arrayOf(owner))
        }
    }

    private fun waitFor(describe: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Condition not met " + describe() }
            Thread.sleep(100)
        }
    }

    private fun factory(processor: OwnerNotificationProcessor) = object : WorkerFactory() {
        override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
            MonitoringDeliveryWorker(appContext, workerParameters, { processor })
    }

    @Test
    fun workManagerExecutesTheRealOneTimeAndPeriodicRequests() = runBlocking<Unit> {
        val db = newInMemoryPhmsDatabase()
        try {
            val owner = db.userDao().insert(testUser("WorkRun0001"))
            val notifier = Recording()
            WorkManagerTestInitHelper.initializeTestWorkManager(
                context, Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(factory(OwnerNotificationProcessor(db, notifier))).build()
            )
            val work = WorkManager.getInstance(context)
            recordOutOfLimit(db, owner)
            MonitoringWork.wake(context) // The production request, executed by WorkManager.
            waitFor { work.getWorkInfosForUniqueWork(MonitoringWork.WAKE).get(5, TimeUnit.SECONDS).single().state == WorkInfo.State.SUCCEEDED }
            assertEquals(1, notifier.posts.size)

            recordOutOfLimit(db, owner)
            MonitoringWork.schedulePeriodic(context)
            val periodic = work.getWorkInfosForUniqueWork(MonitoringWork.PERIODIC).get(5, TimeUnit.SECONDS).single()
            assertEquals(TimeUnit.MINUTES.toMillis(15), checkNotNull(periodic.periodicityInfo).repeatIntervalMillis)
            checkNotNull(WorkManagerTestInitHelper.getTestDriver(context)).setPeriodDelayMet(periodic.id) // No 15-minute wait.
            waitFor { notifier.posts.size == 2 } // The periodic run processed the second delivery.
            waitFor { work.getWorkInfoById(periodic.id).get(5, TimeUnit.SECONDS)!!.state == WorkInfo.State.ENQUEUED } // Still registered for the next period.
        } finally {
            db.close()
            pausedWorkManager() // Leave a WorkManager that runs nothing for the rest of this process.
        }
    }

    @Test
    fun theWorkerSucceedsAndAsksForARetryOnlyWhenStorageFails() = runBlocking<Unit> {
        val db = newInMemoryPhmsDatabase()
        try {
            val owner = db.userDao().insert(testUser("WorkerNot01"))
            recordOutOfLimit(db, owner)
            val notifier = Recording()
            fun worker() = TestListenableWorkerBuilder<MonitoringDeliveryWorker>(context).setWorkerFactory(factory(OwnerNotificationProcessor(db, notifier))).build()
            assertEquals(ListenableWorker.Result.success(), worker().doWork())
            assertEquals(1, notifier.posts.size)
            notifier.availability = NotificationAvailability.PERMISSION_DENIED
            assertEquals(ListenableWorker.Result.success(), worker().doWork()) // Not a retry loop.
            db.openHelper.writableDatabase.execSQL("ALTER TABLE alert_deliveries RENAME TO alert_deliveries_unavailable")
            assertEquals(ListenableWorker.Result.retry(), worker().doWork())
            db.openHelper.writableDatabase.execSQL("ALTER TABLE alert_deliveries_unavailable RENAME TO alert_deliveries")
        } finally {
            db.close()
        }
    }

    // ---- Taps ----

    @Test
    fun theTapIntentOpensOnlyTheNormalSignInFlow() {
        pausedWorkManager()
        val launch = OwnerNotifications.launchIntent(context)
        assertEquals(MainActivity::class.java.name, launch.component?.className)
        assertNull(launch.extras) // No alert, owner, reading or key.
        assertNull(launch.data)
        assertEquals(android.content.Intent.ACTION_MAIN, launch.action)
        ActivityScenario.launch<MainActivity>(launch).use {
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("Welcome to PHMS")).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(compose.onAllNodes(hasText("Dashboard")).fetchSemanticsNodes().isEmpty())
        }
    }
}
