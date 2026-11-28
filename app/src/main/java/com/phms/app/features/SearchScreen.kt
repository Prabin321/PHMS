package com.phms.app.features

import androidx.activity.compose.BackHandler
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import com.phms.app.data.VitalSignsRepository
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionDisplay
import com.phms.app.session.SessionSnapshot
import com.phms.app.vitals.VitalType
import com.phms.app.vitals.toInput
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.time.ZoneId

data class SearchResult(val title: String, val description: String)
data class DoctorVisit(val doctor: String, val date: LocalDate, val time: LocalTime? = null)
data class TakenDose(val medicine: String, val takenAt: LocalDateTime)

// The team implements this interface with its repositories. Each method reads only the given user's records.
interface TeamSearchSource {
    fun vitalSigns(userId: String): List<SearchResult>
    fun appointments(userId: String): List<DoctorVisit>
    fun takenDoses(userId: String): List<TakenDose>
}

enum class SearchCategory(val label: String) {
    DIET("Diet"), NOTES("Notes"), VITALS("Vital signs"), MEDICINES("Medication history"),
    APPOINTMENTS("Appointments"), LAST_VISIT("Last doctor appointment"), NEXT_VISIT("Next doctor appointment")
}

internal class VitalSignsSearchSource(
    private val repository: VitalSignsRepository,
    private val zone: () -> ZoneId = ZoneId::systemDefault
) {
    suspend fun results(userId: String): List<SearchResult> {
        require(userId == repository.userId.toString()) { "Search belongs to another account" }
        val readings = repository.readingsForSearch()
        val localZone = zone()
        val results = readings.mapNotNull { reading ->
            val type = VitalType.fromCode(reading.type) ?: return@mapNotNull null
            if (!reading.value1.isFinite() || reading.value2?.isFinite() == false) return@mapNotNull null
            val entry = reading.toInput(localZone)
            val measurement = if (type.hasSecondValue && entry.value2.isNotEmpty()) {
                "${entry.value1}/${entry.value2}"
            } else entry.value1
            SearchResult(type.label, "${entry.date} ${entry.time} · $measurement ${entry.unit}")
        }
        check(repository.isSessionCurrent()) { "Session ended or changed" }
        return results
    }
}

internal class SearchService(
    private val store: HealthStore,
    private val team: TeamSearchSource?,
    private val medicationHistory: ((String) -> List<TakenDose>)? = null,
    private val vitalSigns: (suspend (String) -> List<SearchResult>)? = null
) {
    suspend fun find(userId: String, query: String, category: SearchCategory): List<SearchResult>? {
        val records = when (category) {
            SearchCategory.DIET -> store.foods(userId).map {
                SearchResult(it.name, "${it.day} · ${it.calories} kcal · ${it.dietType}")
            } + store.weights(userId).asReversed().map {
                SearchResult("Weight", "${it.day} · ${it.kilograms} kg")
            } + store.savedPlans(userId).map {
                SearchResult(it.name, "${it.day} · Target ${it.target ?: "unset"} · Burned ${it.burned} kcal")
            }
            SearchCategory.NOTES -> store.notes(userId).map { note ->
                val description = listOf(note.type.label, note.message, note.author, note.day)
                    .plus(note.fields.values).filter { it.isNotBlank() }.joinToString(" · ")
                SearchResult(note.title, description)
            }
            SearchCategory.VITALS -> (vitalSigns?.invoke(userId) ?: team?.vitalSigns(userId)) ?: return null
            SearchCategory.MEDICINES -> (medicationHistory?.invoke(userId) ?: team?.takenDoses(userId))?.sortedByDescending { it.takenAt }?.map {
                SearchResult(it.medicine, "Taken ${it.takenAt.toLocalDate()} at ${it.takenAt.toLocalTime()}")
            } ?: return null
            SearchCategory.APPOINTMENTS, SearchCategory.LAST_VISIT, SearchCategory.NEXT_VISIT -> {
                val visits = team?.appointments(userId) ?: store.notes(userId)
                    .filter { it.type == NoteType.APPOINTMENT }
                    .mapNotNull { note ->
                        val date = runCatching {
                            LocalDate.parse(note.fields["Appointment date (YYYY-MM-DD)"].orEmpty())
                        }.getOrNull() ?: return@mapNotNull null
                        val time = runCatching {
                            LocalTime.parse(note.fields["Appointment time (HH:mm)"].orEmpty())
                        }.getOrNull()
                        DoctorVisit(note.title, date, time)
                    }
                val today = LocalDate.now()
                val relevant = when (category) {
                    SearchCategory.LAST_VISIT -> listOfNotNull(visits.filter { it.date < today }.maxByOrNull { it.date })
                    SearchCategory.NEXT_VISIT -> listOfNotNull(visits.filter { it.date >= today }.minByOrNull { it.date })
                    else -> visits.sortedBy { it.date }
                }
                relevant.map {
                    val formattedTime = it.time?.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
                    SearchResult(it.doctor, it.date.toString() +
                        (formattedTime?.let { time -> " · $time" } ?: ""))
                }
            }
        }
        val keyword = query.trim()
        return records.filter {
            it.title.contains(keyword, ignoreCase = true) || it.description.contains(keyword, ignoreCase = true)
        }
    }
}

@Composable
internal fun SearchScreen(service: SearchService, session: SessionBinding, onExit: () -> Unit) {
    val display = remember(session) { SessionDisplay<SearchResponse>(session, SearchResponse.Idle) }
    display.state.collectAsState(initial = null).value // Redraw only. Read results from displayed().
    var sessionEnded by remember(session) { mutableStateOf(false) }
    LaunchedEffect(session, display) {
        session.awaitEnd()
        display.clear()
        sessionEnded = true
    }
    var query by remember(session) { mutableStateOf("") }
    var category by remember(session) { mutableStateOf(SearchCategory.DIET) }
    val task = rememberScreenTask()
    BackHandler(enabled = !task.busy || sessionEnded) { onExit() }

    FeaturePage {
        Heading("Search")
        val current = !sessionEnded && session.isCurrent()
        TextButton(onClick = onExit, enabled = !task.busy || !current) { Text("Exit screen") }
        if (!current) {
            Text("Your session ended. Please sign in again.")
            return@FeaturePage
        }
        Choice("Category", category, SearchCategory.entries, { it.label }) {
            if (!task.busy) {
                category = it
                display.clear()
            }
        }
        val isVisitLookup = category == SearchCategory.LAST_VISIT || category == SearchCategory.NEXT_VISIT
        if (!isVisitLookup) {
            Field("Keyword (optional)", query) {
                if (!task.busy) {
                    query = it
                    display.clear()
                }
            }
        }
        FormButtons("Search", task.busy, {
            val selected = category
            val text = if (isVisitLookup) "" else query
            display.clear()
            task.run({
                session.requireCurrent()
                val results = service.find(session.userId.toString(), text, selected)
                session.requireCurrent()
                SessionSnapshot(session, SearchResponse.Completed(results))
            }) {
                display.accept(it)
            }
        }, {
            query = ""
            display.clear()
        })
        if (task.error.isNotEmpty()) Text(task.error)
        val response = display.displayed()
        if (response is SearchResponse.Completed) {
            val matches = response.results
            when {
                matches == null -> Text("This category requires the team's record provider.")
                matches.isEmpty() -> Text("No results found")
                else -> matches.forEach {
                    Text(it.title)
                    Text(it.description)
                    HorizontalDivider()
                }
            }
        }
    }
}

private sealed interface SearchResponse {
    data object Idle : SearchResponse
    data class Completed(val results: List<SearchResult>?) : SearchResponse
}
