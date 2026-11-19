package com.phms.app.features

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate
import org.json.JSONObject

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

class HealthStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "phms_features.db", null, 1) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE food (
                id INTEGER PRIMARY KEY, owner TEXT NOT NULL, day TEXT NOT NULL,
                name TEXT NOT NULL, calories INTEGER NOT NULL CHECK(calories >= 0), diet_type TEXT NOT NULL
            )"""
        )
        db.execSQL(
            """CREATE TABLE daily_plan (
                owner TEXT NOT NULL, day TEXT NOT NULL, name TEXT NOT NULL,
                target INTEGER, adjustment INTEGER NOT NULL, burned INTEGER NOT NULL,
                PRIMARY KEY(owner, day)
            )"""
        )
        db.execSQL(
            """CREATE TABLE weight (
                owner TEXT NOT NULL, day TEXT NOT NULL, kg REAL NOT NULL CHECK(kg > 0),
                PRIMARY KEY(owner, day)
            )"""
        )
        db.execSQL(
            """CREATE TABLE notes (
                id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, type TEXT NOT NULL,
                title TEXT NOT NULL, message TEXT NOT NULL, priority INTEGER NOT NULL,
                author TEXT NOT NULL, day TEXT NOT NULL
            )"""
        )
        db.execSQL(
            """CREATE TABLE note_details (
                note_id INTEGER PRIMARY KEY REFERENCES notes(id) ON DELETE CASCADE,
                fields TEXT NOT NULL, favorite INTEGER NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX food_owner_day ON food(owner, day)")
        db.execSQL("CREATE INDEX notes_owner ON notes(owner)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Add a migration from version $oldVersion to $newVersion")
    }

    fun foods(owner: String, day: String? = null): List<Food> {
        val sql = "SELECT name, calories, diet_type, day FROM food WHERE owner = ?"
        val filter = if (day == null) "" else " AND day = ?"
        val args = if (day == null) arrayOf(owner) else arrayOf(owner, day)
        return readableDatabase.rows(sql + filter + " ORDER BY day DESC, id DESC", args) {
            Food(getString(0), getInt(1), getString(2), getString(3))
        }
    }

    private fun plan(db: SQLiteDatabase, owner: String, day: String): DailyPlan {
        val daily = db.rows(
            "SELECT name, target, adjustment, burned FROM daily_plan WHERE owner = ? AND day = ?",
            arrayOf(owner, day)
        ) {
            DailyPlan(getString(0), if (isNull(1)) null else getInt(1), getLong(2), getInt(3))
        }.firstOrNull()
        if (daily != null) return daily
        // A new day inherits the plan and target. Its intake adjustment and burned calories start at zero.
        return db.rows(
            """SELECT name, target FROM daily_plan
               WHERE owner = ? AND day < ? ORDER BY day DESC LIMIT 1""",
            arrayOf(owner, day)
        ) {
            DailyPlan(getString(0), if (isNull(1)) null else getInt(1))
        }.firstOrNull() ?: DailyPlan()
    }

    fun dietDay(owner: String, day: String): DietDay =
        DietDay(foods(owner, day), plan(readableDatabase, owner, day))

    // Null means the food was saved. A number means confirmation is needed.
    fun addFood(owner: String, food: Food, confirmed: Boolean): Long? =
        writableDatabase.inTransaction {
            val currentPlan = plan(this, owner, food.day)
            val subtotal = countFoodCalories(this, owner, food.day)
            val projected = (subtotal + currentPlan.adjustment + food.calories).coerceAtLeast(0)
            if (!confirmed && currentPlan.target != null && projected > currentPlan.target) {
                return@inTransaction projected
            }
            insertOrThrow("food", null, ContentValues().apply {
                put("owner", owner)
                put("day", food.day)
                put("name", food.name)
                put("calories", food.calories)
                put("diet_type", food.dietType)
            })
            null
        }

    fun savePlan(owner: String, day: String, name: String, target: Int, intake: Long, burned: Int) {
        writableDatabase.inTransaction {
            val subtotal = countFoodCalories(this, owner, day)
            val id = insertWithOnConflict("daily_plan", null, ContentValues().apply {
                put("owner", owner)
                put("day", day)
                put("name", name)
                put("target", target)
                put("adjustment", intake - subtotal)
                put("burned", burned)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            if (id == -1L) throw SQLiteException("Could not save daily plan")
        }
    }

    private fun countFoodCalories(db: SQLiteDatabase, owner: String, day: String): Long =
        db.rows(
            "SELECT COALESCE(SUM(calories), 0) FROM food WHERE owner = ? AND day = ?",
            arrayOf(owner, day)
        ) { getLong(0) }.single()

    fun savedPlans(owner: String): List<SavedPlan> = readableDatabase.rows(
        "SELECT day, name, target, burned FROM daily_plan WHERE owner = ? ORDER BY day DESC",
        arrayOf(owner)
    ) { SavedPlan(getString(0), getString(1), if (isNull(2)) null else getInt(2), getInt(3)) }

    fun weights(owner: String): List<Weight> =
        readableDatabase.rows("SELECT day, kg FROM weight WHERE owner = ? ORDER BY day", arrayOf(owner)) {
            Weight(getString(0), getDouble(1))
        }

    fun saveWeight(owner: String, weight: Weight) {
        val id = writableDatabase.insertWithOnConflict("weight", null, ContentValues().apply {
            put("owner", owner)
            put("day", weight.day)
            put("kg", weight.kilograms)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        if (id == -1L) throw SQLiteException("Could not save weight")
    }

    fun notes(owner: String): List<HealthNote> = readableDatabase.rows(
        """SELECT n.id, n.type, n.title, n.message, n.priority, n.author, n.day, d.fields, d.favorite
           FROM notes n LEFT JOIN note_details d ON n.id = d.note_id
           WHERE n.owner = ? ORDER BY n.day DESC, n.id DESC""",
        arrayOf(owner)
    ) {
        val json = JSONObject(getString(7) ?: "{}")
        HealthNote(
            getLong(0), NoteType.valueOf(getString(1)), getString(2), getString(3),
            getInt(4), getString(5), getString(6),
            json.keys().asSequence().associateWith { json.getString(it) }, getInt(8) == 1
        )
    }

    fun saveNote(owner: String, note: HealthNote) {
        writableDatabase.inTransaction {
            val values = ContentValues().apply {
                put("type", note.type.name)
                put("title", note.title)
                put("message", note.message)
                put("priority", note.priority)
            }
            val id = if (note.id == 0L) {
                values.put("owner", owner)
                values.put("author", note.author)
                values.put("day", LocalDate.now().toString())
                insertOrThrow("notes", null, values)
            } else {
                val changed = update("notes", values, "id = ? AND owner = ?", arrayOf(note.id.toString(), owner))
                if (changed != 1) throw SQLiteException("The note is unavailable")
                note.id
            }

            delete("note_details", "note_id = ?", arrayOf(id.toString()))
            if (note.type != NoteType.GENERAL) {
                val json = JSONObject()
                note.fields.forEach { (label, value) -> json.put(label, value) }
                insertOrThrow("note_details", null, ContentValues().apply {
                    put("note_id", id)
                    put("fields", json.toString())
                    put("favorite", if (note.favorite) 1 else 0)
                })
            }
        }
    }

    fun deleteNote(owner: String, id: Long) {
        writableDatabase.delete("notes", "id = ? AND owner = ?", arrayOf(id.toString(), owner))
    }

    private fun <T> SQLiteDatabase.rows(sql: String, args: Array<String>, map: Cursor.() -> T): List<T> =
        rawQuery(sql, args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.map())
            }
        }

    private fun <T> SQLiteDatabase.inTransaction(action: SQLiteDatabase.() -> T): T {
        beginTransaction()
        try {
            val result = action()
            setTransactionSuccessful()
            return result
        } finally {
            endTransaction()
        }
    }
}
