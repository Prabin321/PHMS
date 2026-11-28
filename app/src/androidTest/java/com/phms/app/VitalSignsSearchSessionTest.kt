package com.phms.app

import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.PhmsDatabase
import com.phms.app.features.HealthStore
import com.phms.app.features.SearchResult
import com.phms.app.features.SearchScreen
import com.phms.app.features.SearchService
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VitalSignsSearchSessionTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var database: PhmsDatabase
    private val elapsed = AtomicLong()
    private val session = SessionManager(elapsed::get)
    private val started = CompletableDeferred<String>()
    private val response = CompletableDeferred<List<SearchResult>>()
    private val cancelledAtReturn = CompletableDeferred<Boolean>()
    private val finished = CompletableDeferred<Unit>()
    private val showingSearch = mutableStateOf(true)

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, PhmsDatabase::class.java
        ).build()
    }

    @After
    fun tearDown() {
        response.complete(emptyList())
        database.close()
    }

    @Test
    fun idleExpiryRejectsAnInFlightResult() = assertInvalidation {
        elapsed.set(10 * 60_000L)
        assertTrue(session.expireIfIdle())
    }

    @Test
    fun accountSwitchRejectsAnInFlightResult() = assertInvalidation { session.login(202L) }

    @Test
    fun sameAccountReloginRejectsAnInFlightResult() = assertInvalidation {
        elapsed.incrementAndGet()
        session.login(101L)
    }

    @Test
    fun leavingSearchCancelsDeliveryEvenIfTheProviderReturnsLater() {
        startSearch()
        compose.runOnIdle { showingSearch.value = false }
        compose.onNodeWithText("Dashboard").assertExists()
        // Reopen while the original provider is still suspended.
        compose.runOnIdle { showingSearch.value = true }
        compose.onNodeWithText("Keyword (optional)").assertExists()
        releaseResult()
        assertEquals(true, cancelledAtReturn.getCompletedOrThrow())
        compose.onNodeWithText(OLD_READING).assertDoesNotExist()
        compose.onNodeWithText(SESSION_ENDED).assertDoesNotExist()
        compose.onNodeWithText("Keyword (optional)").assertExists()
    }

    private fun assertInvalidation(endSession: () -> Unit) {
        startSearch()
        compose.runOnIdle(endSession)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(SESSION_ENDED)).fetchSemanticsNodes().isNotEmpty() }
        releaseResult()
        assertEquals(false, cancelledAtReturn.getCompletedOrThrow())
        compose.onNodeWithText(OLD_READING).assertDoesNotExist()
        compose.onNodeWithText(SESSION_ENDED).assertExists()
        compose.onNodeWithText("Keyword (optional)").assertDoesNotExist()
    }

    private fun startSearch() {
        session.login(101L)
        val binding = checkNotNull(SessionBinding.of(session, 101L))
        val health = HealthStore(database, binding.userId, binding::isCurrent)
        val service = SearchService(health, null, vitalSigns = { owner ->
            val job = currentCoroutineContext().job
            job.invokeOnCompletion { finished.complete(Unit) }
            started.complete(owner)
            // Deliberately return even after disposal to exercise a late provider.
            withContext(NonCancellable) {
                val result = response.await()
                // Inspect cancellation before SearchScreen can reject the result by throwing.
                cancelledAtReturn.complete(job.isCancelled)
                result
            }
        })
        compose.setContent {
            if (showingSearch.value) SearchScreen(service, binding, onExit = { showingSearch.value = false })
            else Text("Dashboard")
        }
        compose.onNodeWithText("Diet").performClick()
        compose.onNodeWithText("Vital signs").performClick()
        compose.onNode(hasText("Search") and hasClickAction()).performClick()
        compose.waitUntil(10_000) { started.isCompleted }
        assertEquals("101", started.getCompletedOrThrow())
        compose.onNodeWithText(OLD_READING).assertDoesNotExist()
    }

    private fun releaseResult() {
        assertTrue(response.complete(listOf(SearchResult("Heart rate", OLD_READING))))
        compose.waitUntil(10_000) { finished.isCompleted }
        compose.waitForIdle()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun <T> CompletableDeferred<T>.getCompletedOrThrow(): T = getCompleted()

    private companion object {
        const val OLD_READING = "2026-11-18 08:09 · 73 bpm"
        const val SESSION_ENDED = "Your session ended. Please sign in again."
    }
}
