package com.phms.app.data

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionDisplay
import com.phms.app.session.SessionSnapshot
import com.phms.app.session.SessionManager
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Vital Signs ownership and interactive-session security on the canonical PhmsDatabase.
 *
 * Every SessionManager here is a test-only instance with a controllable clock; production uses
 * the single instance owned by LoginViewModel through `SessionBinding.of(login, userId)`.
 */
@RunWith(AndroidJUnit4::class)
class VitalSignsOwnershipTest {

    private lateinit var db: PhmsDatabase

    /** Runs synchronously as each SQL statement starts, to inject a session change mid-operation. */
    @Volatile private var onSql: ((String) -> Unit)? = null

    @Volatile private var now = 0L
    private val session = SessionManager { now }

    private var alice = 0L
    private var bob = 0L

    @Before
    fun setUp() = runBlocking<Unit> {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), PhmsDatabase::class.java)
            .addCallback(PhmsDatabase.MEDICINE_TYPE_SEED)
            .setQueryCallback({ sql, _ -> onSql?.invoke(sql) }, Executor { it.run() })
            .build()
        alice = db.userDao().insert(testUser("AliceVit1"))
        bob = db.userDao().insert(testUser("BobVit002"))
    }

    @After
    fun tearDown() {
        onSql = null
        db.close()
    }

    private fun signIn(userId: Long, manager: SessionManager = session): VitalSignsRepository {
        manager.login(userId)
        return VitalSignsRepository(db, checkNotNull(SessionBinding.of(manager, userId)))
    }

    // ---- Ownership and account deletion (unchanged contract) ----

    @Test
    fun deletingAccountCascadesVitalsAndLeavesOtherAccountsAndTablesUntouched() = runBlocking<Unit> {
        for (owner in listOf(alice, bob)) {
            db.loginLogDao().insert(LoginLogEntity(userId = owner, loggedInAt = 1L))
            db.doctorDao().insert(DoctorEntity(userId = owner, name = "Dr. $owner", phone = null, email = "d$owner@example.test"))
            db.healthRecordsDao().insertFood(FoodEntity(userId = owner, day = "2026-11-26", name = "Oats", calories = 150, dietType = "Test"))
            db.vitalSignDao().insert(heartRate(owner, 70.0))
            db.vitalSignDao().insert(bloodPressure(owner, 120.0, 80.0))
            db.vitalLimitDao().save(heartRateLimit(owner))
        }

        // Same call LoginViewModel.deleteAccount makes inside its transaction.
        assertEquals(1, db.withTransaction { db.userDao().deleteById(alice) })

        assertNull(db.userDao().findById(alice))
        assertTrue(db.vitalSignDao().observeForUser(alice).first().isEmpty())
        assertTrue(db.vitalLimitDao().observeForUser(alice).first().isEmpty())
        assertNull(db.loginLogDao().latestForUser(alice))
        assertTrue(db.doctorDao().listForUser(alice).isEmpty())
        assertTrue(db.healthRecordsDao().foods(alice).isEmpty())

        assertNotNull(db.userDao().findById(bob))
        assertEquals(2, db.vitalSignDao().observeForUser(bob).first().size)
        assertEquals(1, db.vitalLimitDao().observeForUser(bob).first().size)
        assertNotNull(db.loginLogDao().latestForUser(bob))
        assertEquals(1, db.doctorDao().listForUser(bob).size)
        assertEquals(1, db.healthRecordsDao().foods(bob).size)
        db.query("SELECT COUNT(*) FROM medicine_types WHERE userId IS NULL", null).use {
            it.moveToFirst()
            assertEquals(8, it.getInt(0))
        }
    }

    @Test
    fun repositoryAlwaysWritesTheBoundOwnerAndCannotTouchAnotherAccount() = runBlocking<Unit> {
        // Two separate test sessions so both accounts can be signed in at once.
        val aliceVitals = signIn(alice, SessionManager { now })
        val bobVitals = signIn(bob, SessionManager { now })

        val id = aliceVitals.addReading(heartRate(bob, 70.0).copy(id = 999)) // Forged owner and id ignored.
        assertEquals(alice, db.vitalSignDao().getById(id, alice)!!.userId)
        assertTrue(bobVitals.observeReadings().firstValue().valueIfCurrent()!!.isEmpty())

        assertNull(bobVitals.findReading(id))
        assertFalse(bobVitals.editReading(id, 1.0, null, VitalSignEntity.UNIT_BPM, 1L, 1L, true))
        assertFalse(bobVitals.deleteReading(id))
        assertEquals(70.0, aliceVitals.findReading(id)!!.value1, 0.0)

        bobVitals.saveLimits(heartRateLimit(alice, min = 1.0, max = 2.0))
        assertNull(aliceVitals.limitsFor(VitalSignEntity.TYPE_HEART_RATE))
        assertEquals(1.0, bobVitals.limitsFor(VitalSignEntity.TYPE_HEART_RATE)!!.min1, 0.0)
    }

    @Test
    fun bindingRequiresTheSignedInAccount() {
        assertNull(SessionBinding.of(session, alice)) // Nobody signed in.
        session.login(bob)
        assertNull(SessionBinding.of(session, alice)) // Another account is signed in.
        assertNotNull(SessionBinding.of(session, bob))
    }

    // ---- Observed flows: raw snapshot delivery vs. session-authorized display ----

    /**
     * The deterministic stale hand-off. Alice's collector is held while it holds a raw snapshot
     * that the pipeline already delivered (reading 2 inserted while the collector was busy).
     * Alice logs out before the collector accepts it. On resume the display rejects it, stays
     * cleared, and no Alice record can be accepted by a later session.
     */
    @Test
    fun staleQueuedEmissionIsNeverAcceptedAfterLogout() = runBlocking<Unit> {
        val vitals = signIn(alice)
        vitals.addReading(heartRate(alice, 70.0, recordedAt = 100L))
        val display = vitals.newDisplay(emptyList<VitalSignEntity>())

        val raw = Channel<SessionSnapshot<List<VitalSignEntity>>>(Channel.UNLIMITED)
        val acceptedResults = Channel<Boolean>(Channel.UNLIMITED)
        val holdingFirst = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val holdingSecond = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        val collector = launch(Dispatchers.Default) {
            var count = 0
            vitals.observeReadings().collect { snapshot ->
                count++
                raw.send(snapshot)
                if (count == 2) { holdingSecond.complete(Unit); releaseSecond.await() } // Queued, not yet accepted.
                acceptedResults.send(display.accept(snapshot))
                if (count == 1) { holdingFirst.complete(Unit); releaseFirst.await() }   // Collector busy.
            }
        }

        assertTrue(acceptedResults.next())
        assertEquals(1, display.displayed().size)
        holdingFirst.await()

        // A second reading is emitted while the collector is still busy with the first.
        db.vitalSignDao().insert(heartRate(alice, 75.0, recordedAt = 200L))
        releaseFirst.complete(Unit)
        withTimeout(TIMEOUT) { holdingSecond.await() }
        raw.next() // First snapshot.
        val stale = raw.next()
        // Raw delivery: the queued snapshot really holds both of Alice's readings.
        assertEquals(listOf(200L, 100L), stale.valueIfCurrent()!!.map { it.recordedAt })
        session.logout() // Before the collector accepts the queued emission.
        releaseSecond.complete(Unit)

        assertFalse("stale list must be rejected", acceptedResults.next())
        assertTrue(display.displayed().isEmpty())
        assertTrue(display.state.firstValue().valueIfCurrent().isNullOrEmpty())
        withTimeout(TIMEOUT) { collector.join() } // Raw flow completes after the session ended.

        // The snapshot itself is now unreadable; only the display decides what is shown.
        assertNull(stale.valueIfCurrent())

        // A later session (Bob, then a new Alice login) can never accept the old snapshot.
        val bobVitals = signIn(bob)
        val bobDisplay = bobVitals.newDisplay(emptyList<VitalSignEntity>())
        assertFalse(bobDisplay.accept(stale))
        assertTrue(bobDisplay.displayed().isEmpty())
        session.logout()
        val aliceAgain = signIn(alice)
        val againDisplay = aliceAgain.newDisplay(emptyList<VitalSignEntity>())
        assertFalse(againDisplay.accept(stale))
        assertFalse(display.accept(stale))
        assertTrue(againDisplay.displayed().isEmpty())
        // The new login sees Alice's records only through its own fresh observation.
        assertTrue(againDisplay.accept(aliceAgain.observeReadings().firstValue()))
        assertEquals(2, againDisplay.displayed().size)
    }

    /**
     * Same race without completing the hand-off first: the collector is held while the producer
     * is suspended handing over reading 2, and logout happens during that suspension. Whether
     * the raw hand-off then completes is a scheduling race; either way the display must not accept it.
     */
    @Test
    fun suspendedHandoffDuringLogoutIsNeverDisplayed() = runBlocking<Unit> {
        val vitals = signIn(alice)
        vitals.addReading(heartRate(alice, 70.0))
        val display = vitals.newDisplay(emptyList<VitalSignEntity>())
        val delivered = Channel<Int>(Channel.UNLIMITED)
        val acceptedResults = Channel<Boolean>(Channel.UNLIMITED)
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val requeried = CompletableDeferred<Unit>()
        onSql = { sql -> if (sql.contains("FROM vital_signs WHERE userId") && holding.isCompleted) requeried.complete(Unit) }
        val collector = launch(Dispatchers.Default) {
            var count = 0
            vitals.observeReadings().collect { snapshot ->
                count++
                delivered.send(count)
                acceptedResults.send(display.accept(snapshot))
                if (count == 1) { holding.complete(Unit); release.await() }
            }
        }
        assertEquals(1, delivered.next())
        assertTrue(acceptedResults.next())
        holding.await()
        db.vitalSignDao().insert(heartRate(alice, 75.0))
        withTimeout(TIMEOUT) { requeried.await() } // Room re-ran the query; its hand-off waits on the busy collector.
        session.logout()
        release.complete(Unit)
        withTimeout(TIMEOUT) { collector.join() }
        delivered.close()
        acceptedResults.close()
        val laterAccepted = acceptedResults.consumeAsFlow().toList()
        assertTrue("no snapshot accepted after logout: $laterAccepted", laterAccepted.none { it })
        assertTrue(display.displayed().isEmpty())
        assertTrue(display.state.firstValue().valueIfCurrent().isNullOrEmpty())
    }

    /**
     * Final display boundary. A consumer collects a populated emission from `SessionDisplay.state`
     * and is held before rendering it. The session is invalidated (logout / switch to Bob / new
     * Alice login), then the consumer resumes and renders through the supported API. Receiving
     * the historical emission is allowed; it must not authorize showing Alice's records.
     */
    @Test
    fun heldStateEmissionCannotBeRenderedAfterLogoutSwitchOrRelogin() = runBlocking<Unit> {
        renderAfterInvalidation("logout") { session.logout() }
        renderAfterInvalidation("switch to Bob") { session.logout(); session.login(bob) }
        renderAfterInvalidation("new Alice login") { session.logout(); session.login(alice) }
    }

    private suspend fun CoroutineScope.renderAfterInvalidation(label: String, invalidate: () -> Unit) {
        session.logout()
        val vitals = signIn(alice)
        vitals.addReading(heartRate(alice, 70.0))
        val display = vitals.newDisplay(emptyList<VitalSignEntity>())
        val collecting = launch(Dispatchers.Default) { display.collectFrom(vitals.observeReadings()) }

        val received = CompletableDeferred<SessionSnapshot<List<VitalSignEntity>>>()
        val resume = CompletableDeferred<Unit>()
        val rendered = CompletableDeferred<Pair<List<VitalSignEntity>?, List<VitalSignEntity>>>()
        val consumer = launch(Dispatchers.Default) {
            // A UI collector: takes a populated emission, then is suspended before it renders.
            val emission = display.state.first { it.valueIfCurrent()?.isNotEmpty() == true }
            received.complete(emission)
            resume.await()
            // Render boundary: the held emission's value (re-authorized) and displayed().
            rendered.complete(emission.valueIfCurrent() to display.displayed())
        }

        val held = withTimeout(TIMEOUT) { received.await() }
        // Receipt: the historical emission really carried Alice's record while she was signed in.
        assertEquals(label, listOf(alice), held.valueIfCurrent()!!.map { it.userId })

        invalidate()
        resume.complete(Unit)
        val (heldValue, shown) = withTimeout(TIMEOUT) { rendered.await() }
        assertNull("$label: held emission must not be renderable", heldValue)
        assertTrue("$label: displayed() must be empty", shown.isEmpty())
        assertTrue("$label: later emissions are not renderable",
            display.state.firstValue().valueIfCurrent().isNullOrEmpty())
        withTimeout(TIMEOUT) { consumer.join(); collecting.join() }

        // Whoever is signed in now cannot show Alice's earlier records through their own display.
        val current = session.currentUserId.value
        if (current != null) {
            val currentDisplay = VitalSignsRepository(db, checkNotNull(SessionBinding.of(session, current)))
                .newDisplay(emptyList<VitalSignEntity>())
            assertFalse("$label: other display accepted stale data", currentDisplay.accept(held))
            assertTrue(currentDisplay.displayed().isEmpty())
        }
        db.vitalSignDao().observeForUser(alice).first().forEach { db.vitalSignDao().deleteById(it.id, alice) }
    }

    @Test
    fun liveDisplayClearsOnLogoutAndIgnoresLaterChanges() = runBlocking<Unit> {
        val vitals = signIn(alice)
        vitals.addReading(heartRate(alice, 70.0))
        val display = vitals.newDisplay(emptyList<VitalSignEntity>())
        val collecting = launch(Dispatchers.Default) { display.collectFrom(vitals.observeReadings()) }
        awaitShown(display) { it.size == 1 }

        session.logout()
        assertTrue(display.displayed().isEmpty()) // Read-time check: cleared before any emission.
        assertTrue(display.state.firstValue().valueIfCurrent().isNullOrEmpty())
        withTimeout(TIMEOUT) { collecting.join() }

        db.vitalSignDao().insert(heartRate(alice, 71.0))
        assertTrue(display.displayed().isEmpty())
    }

    @Test
    fun observingAfterLogoutDeliversAndDisplaysNothing() = runBlocking<Unit> {
        val vitals = signIn(alice)
        vitals.addReading(heartRate(alice, 70.0))
        vitals.saveLimits(heartRateLimit(alice))
        session.logout()

        assertTrue(vitals.observeReadings().allValues().isEmpty())
        assertTrue(vitals.observeReadings(VitalSignEntity.TYPE_HEART_RATE).allValues().isEmpty())
        assertTrue(vitals.observeLimits().allValues().isEmpty())
        val display = vitals.newDisplay(emptyList<VitalSignEntity>())
        withTimeout(TIMEOUT) { display.collectFrom(vitals.observeReadings()) }
        assertTrue(display.displayed().isEmpty())
        assertSessionRejected(vitals)
    }

    @Test
    fun inactivityExpiryClearsDisplayAndRejectsOperations() = runBlocking<Unit> {
        val vitals = signIn(alice)
        vitals.addReading(heartRate(alice, 70.0))
        val display = vitals.newDisplay(emptyList<VitalSignEntity>())
        val collecting = launch(Dispatchers.Default) { display.collectFrom(vitals.observeReadings()) }
        awaitShown(display) { it.size == 1 }
        val snapshot = vitals.observeReadings().firstValue()

        // Ten idle minutes pass. Nothing calls expireIfIdle(); reads are re-authorized anyway.
        now += 10 * 60 * 1000L
        assertTrue(display.displayed().isEmpty())
        assertNull(snapshot.valueIfCurrent())
        assertFalse(display.accept(snapshot))
        withTimeout(TIMEOUT) { collecting.join() } // The binding notices expiry and ends the observation.
        assertSessionRejected(vitals)
    }

    @Test
    fun switchingFromAliceToBobNeverShowsAlicesRecords() = runBlocking<Unit> {
        val aliceVitals = signIn(alice)
        aliceVitals.addReading(heartRate(alice, 70.0))
        val aliceDisplay = aliceVitals.newDisplay(emptyList<VitalSignEntity>())
        val collecting = launch(Dispatchers.Default) { aliceDisplay.collectFrom(aliceVitals.observeReadings()) }
        awaitShown(aliceDisplay) { it.size == 1 }
        val aliceSnapshot = aliceVitals.observeReadings().firstValue()

        session.logout()
        val bobVitals = signIn(bob)
        withTimeout(TIMEOUT) { collecting.join() }

        assertTrue(aliceDisplay.displayed().isEmpty())
        assertFalse(aliceDisplay.accept(aliceSnapshot))
        assertSessionRejected(aliceVitals)
        assertTrue(aliceVitals.observeReadings().allValues().isEmpty())

        val bobDisplay = bobVitals.newDisplay(emptyList<VitalSignEntity>())
        assertFalse(bobDisplay.accept(aliceSnapshot))
        bobVitals.addReading(heartRate(bob, 90.0))
        assertTrue(bobDisplay.accept(bobVitals.observeReadings().firstValue()))
        assertEquals(listOf(bob), bobDisplay.displayed().map { it.userId })
        assertEquals(1, db.vitalSignDao().observeForUser(alice).first().size)
    }

    @Test
    fun newLoginToTheSameAccountDoesNotReactivateAnOldRepositoryOrDisplay() = runBlocking<Unit> {
        val old = signIn(alice)
        val id = old.addReading(heartRate(alice, 70.0))
        val oldDisplay = old.newDisplay(emptyList<VitalSignEntity>())
        val oldSnapshot = old.observeReadings().firstValue()
        assertTrue(oldDisplay.accept(oldSnapshot))

        session.logout()
        val fresh = signIn(alice)

        assertTrue(oldDisplay.displayed().isEmpty())
        assertNull(oldSnapshot.valueIfCurrent())
        assertFalse(oldDisplay.accept(oldSnapshot))
        assertSessionRejected(old, id)
        assertTrue(old.observeReadings().allValues().isEmpty())

        val freshDisplay = fresh.newDisplay(emptyList<VitalSignEntity>())
        assertFalse(freshDisplay.accept(oldSnapshot)) // Same account, earlier login.
        assertEquals(70.0, fresh.findReading(id)!!.value1, 0.0)
        assertTrue(freshDisplay.accept(fresh.observeReadings().firstValue()))
        assertEquals(1, freshDisplay.displayed().size)
    }

    // ---- Operations racing with a session change ----

    @Test
    fun suspendedReadThatFinishesAfterTheSessionChangesReturnsNothing() = runBlocking<Unit> {
        val vitals = signIn(alice)
        val id = vitals.addReading(heartRate(alice, 70.0))
        vitals.saveLimits(heartRateLimit(alice))

        // The row exists and the query really runs; the session ends while it is in flight.
        logoutWhileRunning("FROM vital_signs WHERE id")
        assertThrows(IllegalStateException::class.java) { runBlocking { vitals.findReading(id) } }
        assertNull(session.currentUserId.value)

        val current = signIn(alice)
        logoutWhileRunning("FROM vital_limits WHERE userId")
        assertThrows(IllegalStateException::class.java) {
            runBlocking { current.limitsFor(VitalSignEntity.TYPE_HEART_RATE) }
        }
    }

    @Test
    fun writeRacingWithLogoutRollsBackAndSavesNothing() = runBlocking<Unit> {
        val vitals = signIn(alice)
        logoutWhileRunning("INSERT")
        assertThrows(IllegalStateException::class.java) { runBlocking { vitals.addReading(heartRate(alice, 70.0)) } }
        assertTrue(db.vitalSignDao().observeForUser(alice).first().isEmpty())

        val again = signIn(alice)
        val id = again.addReading(heartRate(alice, 70.0))
        logoutWhileRunning("UPDATE vital_signs")
        assertThrows(IllegalStateException::class.java) {
            runBlocking { again.editReading(id, 200.0, null, VitalSignEntity.UNIT_BPM, 9L, 9L, true) }
        }
        assertEquals(70.0, db.vitalSignDao().getById(id, alice)!!.value1, 0.0)

        val third = signIn(alice)
        logoutWhileRunning("DELETE FROM vital_signs")
        assertThrows(IllegalStateException::class.java) { runBlocking { third.deleteReading(id) } }
        assertNotNull(db.vitalSignDao().getById(id, alice))

        val fourth = signIn(alice)
        logoutWhileRunning("vital_limits")
        assertThrows(IllegalStateException::class.java) { runBlocking { fourth.saveLimits(heartRateLimit(alice)) } }
        assertNull(db.vitalLimitDao().getForUserAndType(alice, VitalSignEntity.TYPE_HEART_RATE))
    }

    /**
     * Authorization point: the final session check inside the write transaction. Here logout
     * happens after that check, while Room is ending (committing) the transaction. The write was
     * authorized, so it commits, owned by Alice; the ended session can no longer read or display it.
     */
    @Test
    fun writeAuthorizedAtTheFinalCheckCommitsEvenIfLogoutFollows() = runBlocking<Unit> {
        val vitals = signIn(alice)
        val display = vitals.newDisplay(emptyList<VitalSignEntity>())
        // Observed statement order for one addReading: BEGIN EXCLUSIVE (ours), BEGIN IMMEDIATE
        // (Room's insert), INSERT, TRANSACTION SUCCESSFUL, END TRANSACTION (insert),
        // TRANSACTION SUCCESSFUL, END TRANSACTION (ours = commit). Log out on the second END on
        // the thread that ran our INSERT; Room's invalidation tracker uses other threads.
        var writer: Thread? = null
        var ends = 0
        onSql = { sql ->
            val thread = Thread.currentThread()
            if (sql.startsWith("INSERT OR ABORT INTO `vital_signs`")) writer = thread
            else if (writer === thread && sql == "END TRANSACTION" && ++ends == 2) {
                onSql = null
                session.logout()
            }
        }
        val id = vitals.addReading(heartRate(alice, 70.0))
        assertNull("logout was injected at commit", session.currentUserId.value)
        assertEquals(alice, db.vitalSignDao().getById(id, alice)!!.userId)
        assertNull(db.vitalSignDao().getById(id, bob))
        assertTrue(vitals.observeReadings().allValues().isEmpty())
        assertTrue(display.displayed().isEmpty())
        assertSessionRejected(vitals, id)
    }

    @Test
    fun concurrentWritesDuringLogoutSaveExactlyTheAcknowledgedRows() = runBlocking<Unit> {
        val vitals = signIn(alice)
        val acknowledged = AtomicInteger()
        val attempts = (1..60).map { n ->
            async(Dispatchers.IO) {
                try {
                    vitals.addReading(heartRate(alice, n.toDouble()))
                    acknowledged.incrementAndGet()
                } catch (_: IllegalStateException) {
                    // Rejected or rolled back because the session ended.
                }
            }
        }
        delay(5)
        session.logout()
        attempts.awaitAll()

        assertEquals(acknowledged.get(), db.vitalSignDao().observeForUser(alice).first().size)
        assertThrows(IllegalStateException::class.java) { runBlocking { vitals.addReading(heartRate(alice, 1.0)) } }
        assertEquals(acknowledged.get(), db.vitalSignDao().observeForUser(alice).first().size)
    }

    // ---- Helpers ----

    /** The next statement whose SQL contains [fragment] logs the session out just as it runs. */
    private fun logoutWhileRunning(fragment: String, occurrence: Int = 1) {
        var seen = 0
        onSql = { sql ->
            if (sql.contains(fragment) && ++seen == occurrence) {
                onSql = null
                session.logout()
            }
        }
    }

    private fun assertSessionRejected(repository: VitalSignsRepository, id: Long = 1L) {
        assertThrows(IllegalStateException::class.java) { runBlocking { repository.addReading(heartRate(1, 1.0)) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { repository.findReading(id) } }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { repository.editReading(id, 1.0, null, VitalSignEntity.UNIT_BPM, 1L, 1L, false) }
        }
        assertThrows(IllegalStateException::class.java) { runBlocking { repository.deleteReading(id) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { repository.saveLimits(heartRateLimit(1)) } }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { repository.limitsFor(VitalSignEntity.TYPE_HEART_RATE) }
        }
    }

    private suspend fun <T> Flow<T>.firstValue(): T = withTimeout(TIMEOUT) { first() }

    private suspend fun <T> Flow<T>.allValues(): List<T> = withTimeout(TIMEOUT) { toList() }

    private suspend fun <T> Channel<T>.next(): T = withTimeout(TIMEOUT) { receive() }

    private suspend fun <T : Any> awaitShown(display: SessionDisplay<T>, condition: (T) -> Boolean) {
        withTimeout(TIMEOUT) { display.state.first { it.valueIfCurrent()?.let(condition) == true } }
    }

    private companion object {
        const val TIMEOUT = 5_000L
    }
}
