package com.phms.app.data

import android.database.sqlite.SQLiteException
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.withTransaction
import java.util.Locale
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "medicine_types",
    foreignKeys = [ForeignKey(
        entity = UserEntity::class,
        parentColumns = ["id"],
        childColumns = ["userId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["userId", "normalizedName"], unique = true)]
)
internal data class MedicineTypeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val userId: Long?,
    val name: String,
    val normalizedName: String
)

internal data class MedicineTypeOption(val id: Long, val name: String)

@Dao
internal interface MedicineTypeDao {
    // A null owner marks a shared starter type.
    @Query("""
        SELECT id, name FROM medicine_types
        WHERE userId IS NULL OR userId = :userId
        ORDER BY normalizedName, id
    """)
    fun observeAvailable(userId: Long): Flow<List<MedicineTypeOption>>

    @Query("""
        SELECT EXISTS(
            SELECT 1 FROM medicine_types
            WHERE (userId IS NULL OR userId = :userId) AND normalizedName = :normalizedName
        )
    """)
    suspend fun hasAvailableName(userId: Long, normalizedName: String): Boolean

    @Insert
    suspend fun insert(type: MedicineTypeEntity)
}

internal enum class MedicineTypeSaveResult {
    Added,
    MissingName,
    Duplicate,
    Unavailable
}

internal class MedicineTypeRepository(private val database: PhmsDatabase, private val userId: Long) {
    private val dao = database.medicineTypeDao()

    fun observeAvailable(): Flow<List<MedicineTypeOption>> = dao.observeAvailable(userId)

    suspend fun add(rawName: String): MedicineTypeSaveResult {
        val name = rawName.trim()
        if (name.isEmpty()) return MedicineTypeSaveResult.MissingName
        val normalizedName = name.lowercase(Locale.ROOT)
        return try {
            database.withTransaction {
                if (dao.hasAvailableName(userId, normalizedName)) {
                    MedicineTypeSaveResult.Duplicate
                } else {
                    dao.insert(MedicineTypeEntity(userId = userId, name = name, normalizedName = normalizedName))
                    MedicineTypeSaveResult.Added
                }
            }
        } catch (_: SQLiteException) {
            MedicineTypeSaveResult.Unavailable
        }
    }
}
