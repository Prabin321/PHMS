package com.phms.app.features

import com.phms.app.data.DailyPlanEntity
import com.phms.app.data.FoodEntity
import com.phms.app.data.HealthRecordsDao
import com.phms.app.data.NoteDetailsEntity
import com.phms.app.data.NoteEntity
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.WeightEntity
import java.time.LocalDate
import org.json.JSONObject

// Feature-screen data models remain compatible with the original teammate UI.
data class Food(val name: String, val calories: Int, val dietType: String, val day: String)
data class DailyPlan(
    val name: String = "",
    val target: Int? = null,
    val adjustment: Long = 0,
    val burned: Int = 0
)
data class DietDay(val foods: List<Food>, val plan: DailyPlan) {
    val foodTotal: Long get() = foods.sumOf { it.calories.toLong() }
    val intake: Long get() = (foodTotal + plan.adjustment).coerceAtLeast(0)
}
data class SavedPlan(val day: String, val name: String, val target: Int?, val burned: Int)
data class Weight(val day: String, val kilograms: Double)

enum class NoteType(val label: String, val fields: List<String>) {
    GENERAL("General Note", listOf("Title", "Message")),
    APPOINTMENT("Doctor Appointment", listOf("Doctor", "Appointment date (YYYY-MM-DD)", "Visit notes")),
    RECIPE("Recipe", listOf("Recipe name", "Ingredients", "Steps", "Calories", "Cook time (minutes)", "Rating (1–5)")),
    DIET("Diet Description", listOf("Diet name", "Type of diet", "Description", "Goal", "Calories", "Foods to avoid")),
    ARTICLE("Health Article", listOf("Article name", "Article author", "Description", "Sources", "Date written (YYYY-MM-DD)"))
}
data class HealthNote(
    val id: Long = 0,
    val type: NoteType = NoteType.GENERAL,
    val title: String = "",
    val message: String = "",
    val priority: Int = 3,
    val author: String = "",
    val day: String = "",
    val fields: Map<String, String> = emptyMap(),
    val favorite: Boolean = false
)

/**
 * A compatibility adapter for the teammate's screens. All writes go through the
 * existing PHMS Room database. No independent SQLiteOpenHelper or database file.
 *
 * Each adapter is bound to one numeric owner and original authenticated session.
 * A stale or switched session must never update another account's records.
 */
internal class HealthStore(
    private val database: PhmsDatabase,
    private val userId: Long,
    private val isSessionCurrent: () -> Boolean
) {
    private val dao: HealthRecordsDao = database.healthRecordsDao()

    private fun owner(requested: String): Long {
        require(requested == userId.toString()) { "Account identity mismatch" }
        check(isSessionCurrent()) { "Session ended or changed" }
        return userId
    }

    private fun planFor(owner: Long, day: String): DailyPlan {
        val current = dao.plan(owner, day) ?: dao.previousPlan(owner, day)
        return current?.let {
            if (it.day == day) DailyPlan(it.name, it.target, it.adjustment, it.burned)
            else DailyPlan(it.name, it.target)
        } ?: DailyPlan()
    }

    fun foods(owner: String, day: String? = null): List<Food> {
        val id = owner(owner)
        val rows = if (day == null) dao.foods(id) else dao.foodsForDay(id, day)
        return rows.map { Food(it.name, it.calories, it.dietType, it.day) }
    }

    fun dietDay(owner: String, day: String): DietDay {
        val id = owner(owner)
        return DietDay(dao.foodsForDay(id, day).map { Food(it.name, it.calories, it.dietType, it.day) },
            planFor(id, day))
    }

    // A non-null result requests confirmation before exceeding the user's target.
    fun addFood(owner: String, food: Food, confirmed: Boolean): Long? {
        val id = owner(owner)
        require(food.name.isNotBlank() && food.calories >= 0 && food.dietType.isNotBlank())
        return database.runInTransaction<Long?> {
            check(isSessionCurrent()) { "Session ended or changed" }
            val plan = planFor(id, food.day)
            val projected = (dao.calories(id, food.day) + plan.adjustment + food.calories).coerceAtLeast(0)
            if (!confirmed && plan.target != null && projected > plan.target) {
                projected
            } else {
                dao.insertFood(FoodEntity(userId = id, day = food.day, name = food.name,
                    calories = food.calories, dietType = food.dietType))
                null
            }
        }
    }

    fun savePlan(owner: String, day: String, name: String, target: Int, intake: Long, burned: Int) {
        val id = owner(owner)
        require(name.isNotBlank() && target > 0 && intake >= 0 && burned >= 0)
        database.runInTransaction {
            check(isSessionCurrent()) { "Session ended or changed" }
            dao.savePlan(DailyPlanEntity(id, day, name, target,
                intake - dao.calories(id, day), burned))
        }
    }

    fun savedPlans(owner: String): List<SavedPlan> = dao.plans(owner(owner)).map {
        SavedPlan(it.day, it.name, it.target, it.burned)
    }

    fun weights(owner: String): List<Weight> = dao.weights(owner(owner)).map {
        Weight(it.day, it.kilograms)
    }

    fun saveWeight(owner: String, weight: Weight) {
        val id = owner(owner)
        require(weight.kilograms.isFinite() && weight.kilograms > 0)
        database.runInTransaction {
            check(isSessionCurrent()) { "Session ended or changed" }
            dao.saveWeight(WeightEntity(id, weight.day, weight.kilograms))
        }
    }

    fun notes(owner: String): List<HealthNote> {
        val id = owner(owner)
        return dao.notes(id).map { row ->
            val detail = dao.details(row.id)
            val json = JSONObject(detail?.fields ?: "{}")
            val fields = json.keys().asSequence().associateWith { json.getString(it) }
            HealthNote(row.id, NoteType.valueOf(row.type), row.title, row.message,
                row.priority, row.author, row.day, fields, detail?.favorite == true)
        }
    }

    fun saveNote(owner: String, note: HealthNote) {
        val id = owner(owner)
        require(note.title.isNotBlank() && note.priority in 1..5)
        database.runInTransaction {
            check(isSessionCurrent()) { "Session ended or changed" }
            val recordId = if (note.id == 0L) {
                dao.insertNote(NoteEntity(userId = id, type = note.type.name, title = note.title,
                    message = note.message, priority = note.priority, author = note.author,
                    day = LocalDate.now().toString()))
            } else {
                check(dao.updateNote(note.id, id, note.type.name, note.title,
                    note.message, note.priority) == 1) { "Note unavailable for this account" }
                note.id
            }
            dao.deleteDetails(recordId)
            if (note.type != NoteType.GENERAL) {
                val fields = JSONObject()
                note.fields.forEach { (key, value) -> fields.put(key, value) }
                dao.saveDetails(NoteDetailsEntity(recordId, fields.toString(), note.favorite))
            }
        }
    }

    fun deleteNote(owner: String, id: Long) {
        val account = owner(owner)
        database.runInTransaction {
            check(isSessionCurrent()) { "Session ended or changed" }
            dao.deleteNote(account, id)
        }
    }
}
