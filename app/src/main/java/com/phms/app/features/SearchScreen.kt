package com.phms.app.features

import androidx.activity.compose.BackHandler
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import java.time.LocalDate
import java.time.LocalDateTime

data class SearchResult(val title: String, val description: String)
data class DoctorVisit(val doctor: String, val date: LocalDate)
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

internal class SearchService(private val store: HealthStore, private val team: TeamSearchSource?, private val medicationHistory: ((String) -> List<TakenDose>)? = null) {
    fun find(userId: String, query: String, category: SearchCategory): List<SearchResult>? {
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
            SearchCategory.VITALS -> team?.vitalSigns(userId) ?: return null
            SearchCategory.MEDICINES -> (medicationHistory?.invoke(userId) ?: team?.takenDoses(userId))?.sortedByDescending { it.takenAt }?.map {
                SearchResult(it.medicine, "Taken ${it.takenAt.toLocalDate()} at ${it.takenAt.toLocalTime()}")
            } ?: return null
            SearchCategory.APPOINTMENTS, SearchCategory.LAST_VISIT, SearchCategory.NEXT_VISIT -> {
                val visits = team?.appointments(userId) ?: return null
                val today = LocalDate.now()
                val relevant = when (category) {
                    SearchCategory.LAST_VISIT -> listOfNotNull(visits.filter { it.date < today }.maxByOrNull { it.date })
                    SearchCategory.NEXT_VISIT -> listOfNotNull(visits.filter { it.date >= today }.minByOrNull { it.date })
                    else -> visits.sortedBy { it.date }
                }
                relevant.map { SearchResult(it.doctor, it.date.toString()) }
            }
        }
        val keyword = query.trim()
        return records.filter {
            it.title.contains(keyword, ignoreCase = true) || it.description.contains(keyword, ignoreCase = true)
        }
    }
}

@Composable
internal fun SearchScreen(service: SearchService, userId: String, onExit: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(SearchCategory.DIET) }
    var results by remember { mutableStateOf<List<SearchResult>?>(null) }
    var searched by remember { mutableStateOf(false) }
    val task = rememberScreenTask()
    BackHandler(enabled = !task.busy) { onExit() }

    FeaturePage {
        Heading("Search")
        TextButton(onClick = onExit, enabled = !task.busy) { Text("Exit screen") }
        Choice("Category", category, SearchCategory.entries, { it.label }) {
            if (!task.busy) {
                category = it
                searched = false
            }
        }
        val isVisitLookup = category == SearchCategory.LAST_VISIT || category == SearchCategory.NEXT_VISIT
        if (!isVisitLookup) {
            Field("Keyword (optional)", query) {
                if (!task.busy) {
                    query = it
                    searched = false
                }
            }
        }
        FormButtons("Search", task.busy, {
            val selected = category
            val text = if (isVisitLookup) "" else query
            searched = false
            task.run({ service.find(userId, text, selected) }) {
                results = it
                searched = true
            }
        }, {
            query = ""
            results = null
            searched = false
        })
        if (task.error.isNotEmpty()) Text(task.error)
        if (searched) {
            val matches = results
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
