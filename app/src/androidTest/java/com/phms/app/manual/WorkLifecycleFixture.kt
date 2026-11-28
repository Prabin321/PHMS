package com.phms.app.manual

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.AlertDeliveryStore
import com.phms.app.data.OwnerNotificationProcessor
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import com.phms.app.data.VitalSignsRepository
import com.phms.app.monitoring.AndroidOwnerNotifier
import com.phms.app.monitoring.DeliveryChannel
import com.phms.app.monitoring.DeliveryOutcome
import com.phms.app.monitoring.DeliveryState
import com.phms.app.monitoring.MonitoringWork
import com.phms.app.monitoring.OwnerNotifications
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.vitals.VitalAlertHandoff
import com.phms.app.vitals.VitalReadingInput
import com.phms.app.vitals.VitalSaveResult
import com.phms.app.vitals.VitalSignsService
import androidx.work.WorkManager
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Manual Phase 2C lifecycle check with the REAL WorkManager and NotificationManager (see
 * docs/verification/phase2c-workmanager/). Run only through `adb shell am instrument` with
 * `-e phmsWorkLifecycle populate|check|verify` on a clean install; excluded from Gradle runs.
 * It refuses to run over an existing phms.db and removes its own account at the end.
 */
@ManualOnly
@RunWith(AndroidJUnit4::class)
class WorkLifecycleFixture {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val mode: String? get() = InstrumentationRegistry.getArguments().getString("phmsWorkLifecycle")
    private val dir get() = File(context.filesDir, "work-lifecycle").apply { mkdirs() }
    private val stateFile get() = File(dir, "fixture.json")

    private fun evidence(label: String, json: JSONObject) = File(dir, "evidence-$label.json").writeText(json.toString(2))

    private fun delivery(): Long = JSONObject(stateFile.readText()).getLong("deliveryId")

    private fun describe(state: DeliveryState?): String = when (state) {
        null -> "missing"
        is DeliveryState.Pending -> "PENDING attempts=${state.attemptsMade}"
        is DeliveryState.InFlight -> "IN_FLIGHT generation=${state.generation} leaseExpired=${state.leaseUntil <= System.currentTimeMillis()}"
        is DeliveryState.Completed -> "COMPLETED generation=${state.generation} outcome=${if (state.outcome == DeliveryOutcome.PostedLocally) "POSTED_LOCALLY" else "OTHER"}"
        is DeliveryState.Skipped -> "SKIPPED generation=${state.generation} code=${state.code}"
        is DeliveryState.Exhausted -> "EXHAUSTED attempts=${state.attemptsMade}"
    }

    /** Step 1: an out-of-limit reading whose delivery a worker claimed and then "died" holding (2 s lease). */
    @Test
    fun populate() = runBlocking<Unit> {
        assumeTrue(mode == "populate")
        check(!context.getDatabasePath(PhmsDatabase.NAME).exists()) { "phms.db already exists; refusing to touch it" }
        val database = PhmsDatabase.get(context)
        val owner = (UserRepository(database.userDao()).register(
            RegistrationInput("Work", "Lifecycle", "WorkLife01", "work.lifecycle@example.test", "US", "+1",
                "202-555-0101", "Health1!", "What is your birth city?", "Test city")
        ) as RegistrationResult.Success).accountId
        val session = SessionManager().also { it.login(owner) }
        // No wake-up handoff here: the delivery must be recovered by WorkManager, not this process.
        val saved = VitalSignsService(VitalSignsRepository(database, checkNotNull(SessionBinding.of(session, owner))), VitalAlertHandoff.NoDeliveryWorker)
            .record(VitalReadingInput("HEART_RATE", "150", "", "bpm", "2026-11-26", "07:00")) as VitalSaveResult.Saved
        session.logout()
        assertTrue(saved.outOfLimit)
        val claim = AlertDeliveryStore(database, leaseMillis = 2_000).claimDue(System.currentTimeMillis(), DeliveryChannel.LOCAL_NOTIFICATION).claimed.single()
        MonitoringWork.schedulePeriodic(context) // The real WorkManager (JobScheduler-backed).
        stateFile.writeText(JSONObject().put("deliveryId", claim.deliveryId).toString())
        evidence("1-populate", JSONObject()
            .put("delivery", describe(AlertDeliveryStore(database).record(claim.deliveryId)?.state))
            .put("simulated", "a worker claimed attempt 1 with a 2 s lease and its process ended before posting")
            .put("periodicWorkRegistered", true))
    }

    /** Steps 2 and 4: records the delivery state, availability and whether its notification is shown. */
    @Test
    fun check() = runBlocking<Unit> {
        assumeTrue(mode == "check")
        val label = InstrumentationRegistry.getArguments().getString("label") ?: "check"
        val id = delivery()
        val notifier = AndroidOwnerNotifier(context)
        val periodic = WorkManager.getInstance(context).getWorkInfosForUniqueWork(MonitoringWork.PERIODIC).get(10, TimeUnit.SECONDS)
        evidence(label, JSONObject()
            .put("delivery", describe(AlertDeliveryStore(PhmsDatabase.get(context)).record(id)?.state))
            .put("availability", notifier.availability().name)
            .put("notificationShown", id in notifier.activeDeliveryIds())
            .put("periodicWork", periodic.joinToString { "${it.state} every ${(it.periodicityInfo?.repeatIntervalMillis ?: 0) / 60_000} min" }))
    }

    /** Step 5: recovered and posted exactly once; then account deletion cancels the real notification. */
    @Test
    fun verify() = runBlocking<Unit> {
        assumeTrue(mode == "verify")
        val id = delivery()
        val database = PhmsDatabase.get(context)
        val notifier = AndroidOwnerNotifier(context)
        val state = AlertDeliveryStore(database).record(id)?.state
        assertEquals(DeliveryState.Completed(2, DeliveryOutcome.PostedLocally, (state as DeliveryState.Completed).at), state)
        assertTrue(id in notifier.activeDeliveryIds())
        val shown = context.getSystemService(android.app.NotificationManager::class.java).activeNotifications
            .single { it.tag == OwnerNotifications.tag(id) }
        assertEquals(com.phms.app.monitoring.MonitoringNotificationText.BODY, shown.notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString())
        val owner = database.userDao().findById(database.monitoringDao().delivery(id)!!.alert.userId)!!.id
        assertEquals(1, database.userDao().deleteById(owner))
        val cancelled = OwnerNotificationProcessor(database, notifier).reconcile()
        Thread.sleep(500)
        assertFalse(id in notifier.activeDeliveryIds())
        evidence("5-verify", JSONObject()
            .put("delivery", describe(state))
            .put("recoveredAsGeneration", 2)
            .put("notificationTag", "phms-monitoring:<delivery id>")
            .put("notificationTextGeneric", true)
            .put("accountDeletedThenNotificationsCancelled", cancelled)
            .put("notificationShownAfterDeletion", id in notifier.activeDeliveryIds())
            .put("result", "all assertions passed"))
    }
}
