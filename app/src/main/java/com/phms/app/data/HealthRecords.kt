package com.phms.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

@Entity(
    tableName = "food",
    foreignKeys = [ForeignKey(entity = UserEntity::class, parentColumns = ["id"],
        childColumns = ["userId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("userId")]
)
internal data class FoodEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val userId: Long,
    val day: String,
    val name: String,
    val calories: Int,
    val dietType: String
)

@Entity(
    tableName = "daily_plan",
    primaryKeys = ["userId", "day"],
    foreignKeys = [ForeignKey(entity = UserEntity::class, parentColumns = ["id"],
        childColumns = ["userId"], onDelete = ForeignKey.CASCADE)]
)
internal data class DailyPlanEntity(
    val userId: Long,
    val day: String,
    val name: String,
    val target: Int?,
    val adjustment: Long,
    val burned: Int
)

@Entity(
    tableName = "weight",
    primaryKeys = ["userId", "day"],
    foreignKeys = [ForeignKey(entity = UserEntity::class, parentColumns = ["id"],
        childColumns = ["userId"], onDelete = ForeignKey.CASCADE)]
)
internal data class WeightEntity(
    val userId: Long,
    val day: String,
    val kilograms: Double
)

@Entity(
    tableName = "notes",
    foreignKeys = [ForeignKey(entity = UserEntity::class, parentColumns = ["id"],
        childColumns = ["userId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("userId")]
)
internal data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val userId: Long,
    val type: String,
    val title: String,
    val message: String,
    val priority: Int,
    val author: String,
    val day: String
)

@Entity(
    tableName = "note_details",
    foreignKeys = [ForeignKey(entity = NoteEntity::class, parentColumns = ["id"],
        childColumns = ["noteId"], onDelete = ForeignKey.CASCADE)]
)
internal data class NoteDetailsEntity(
    @PrimaryKey val noteId: Long,
    val fields: String,
    val favorite: Boolean
)

@Dao
internal interface HealthRecordsDao {
    @Query("SELECT * FROM food WHERE userId = :owner ORDER BY day DESC, id DESC")
    fun foods(owner: Long): List<FoodEntity>

    @Query("SELECT * FROM food WHERE userId = :owner AND day = :day ORDER BY id DESC")
    fun foodsForDay(owner: Long, day: String): List<FoodEntity>

    @Insert
    fun insertFood(record: FoodEntity): Long

    @Query("SELECT COALESCE(SUM(calories), 0) FROM food WHERE userId = :owner AND day = :day")
    fun calories(owner: Long, day: String): Long

    @Query("SELECT * FROM daily_plan WHERE userId = :owner AND day = :day LIMIT 1")
    fun plan(owner: Long, day: String): DailyPlanEntity?

    @Query("SELECT * FROM daily_plan WHERE userId = :owner AND day < :day ORDER BY day DESC LIMIT 1")
    fun previousPlan(owner: Long, day: String): DailyPlanEntity?

    @Query("SELECT * FROM daily_plan WHERE userId = :owner ORDER BY day DESC")
    fun plans(owner: Long): List<DailyPlanEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun savePlan(plan: DailyPlanEntity)

    @Query("SELECT * FROM weight WHERE userId = :owner ORDER BY day")
    fun weights(owner: Long): List<WeightEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun saveWeight(weight: WeightEntity)

    @Query("SELECT * FROM notes WHERE userId = :owner ORDER BY day DESC, id DESC")
    fun notes(owner: Long): List<NoteEntity>

    @Query("SELECT * FROM note_details WHERE noteId = :noteId")
    fun details(noteId: Long): NoteDetailsEntity?

    @Insert
    fun insertNote(note: NoteEntity): Long

    @Query("""UPDATE notes SET type = :type, title = :title, message = :message,
        priority = :priority WHERE id = :id AND userId = :owner""")
    fun updateNote(id: Long, owner: Long, type: String, title: String, message: String, priority: Int): Int

    @Query("DELETE FROM note_details WHERE noteId = :id")
    fun deleteDetails(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun saveDetails(details: NoteDetailsEntity)

    @Query("DELETE FROM notes WHERE id = :id AND userId = :owner")
    fun deleteNote(owner: Long, id: Long): Int

    @Query("DELETE FROM notes WHERE userId = :owner")
    fun deleteOwnedNotes(owner: Long)

    @Query("DELETE FROM notes WHERE userId = :owner AND type IN ('GENERAL', 'RECIPE', 'DIET', 'ARTICLE')")
    fun deleteLegacyBackupNotes(owner: Long)

    @Query("DELETE FROM food WHERE userId = :owner")
    fun deleteOwnedFood(owner: Long)

    @Query("DELETE FROM daily_plan WHERE userId = :owner")
    fun deleteOwnedPlans(owner: Long)

    @Query("DELETE FROM weight WHERE userId = :owner")
    fun deleteOwnedWeights(owner: Long)
}
