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

    @Query("SELECT EXISTS(SELECT 1 FROM medicine_types WHERE userId IS NULL AND normalizedName = :normalizedName)")
    suspend fun hasSharedName(normalizedName: String): Boolean

    @Query("DELETE FROM medicine_types WHERE userId = :userId")
    suspend fun deleteOwned(userId: Long): Int

    @Query("SELECT * FROM medicine_types WHERE userId = :userId ORDER BY normalizedName, id")
    suspend fun listOwnedEntities(userId: Long): List<MedicineTypeEntity>

    @Query("SELECT id, name FROM medicine_types WHERE userId = :userId ORDER BY normalizedName, id")
    suspend fun listOwned(userId: Long): List<MedicineTypeOption>

    @Query("SELECT id, name FROM medicine_types WHERE userId = :userId ORDER BY normalizedName, id")
    fun observeOwned(userId: Long): Flow<List<MedicineTypeOption>>

    @Query("SELECT * FROM medicine_types WHERE id = :id AND userId = :userId")
    suspend fun findOwned(id: Long, userId: Long): MedicineTypeEntity?

    @Query("""UPDATE medicine_types SET name = :name, normalizedName = :normalizedName
        WHERE id = :id AND userId = :userId""")
    suspend fun updateOwned(id: Long, userId: Long, name: String, normalizedName: String): Int

    @Insert
    suspend fun insert(type: MedicineTypeEntity)
}

internal enum class MedicineTypeSaveResult {
    Added,
    MissingName,
    Duplicate,
    Unavailable,
    NotOwned
}

internal class MedicineTypeRepository(
    private val database: PhmsDatabase,
    private val userId: Long,
    private val isSessionCurrent: () -> Boolean = { true }
) {
    private val dao = database.medicineTypeDao()

    fun observeAvailable(): Flow<List<MedicineTypeOption>> = dao.observeAvailable(userId)
    fun observeOwned(): Flow<List<MedicineTypeOption>> = dao.observeOwned(userId)

    suspend fun findOwned(id: Long): MedicineTypeEntity? = dao.findOwned(id, userId)

    suspend fun edit(id: Long, rawName: String): MedicineTypeSaveResult {
        val name = rawName.trim()
        if (name.isEmpty()) return MedicineTypeSaveResult.MissingName
        val normalized = name.lowercase(Locale.ROOT)
        return try {
            database.withTransaction {
                check(isSessionCurrent()) { "Session ended or changed" }
                val original = dao.findOwned(id, userId)
                if (original == null) {
                    MedicineTypeSaveResult.NotOwned
                } else if (original.normalizedName != normalized &&
                    dao.hasAvailableName(userId, normalized)
                ) {
                    MedicineTypeSaveResult.Duplicate
                } else {
                    if (dao.updateOwned(id, userId, name, normalized) == 1)
                        MedicineTypeSaveResult.Added else MedicineTypeSaveResult.NotOwned
                }
            }
        } catch (_: SQLiteException) {
            MedicineTypeSaveResult.Unavailable
        }
    }

    suspend fun add(rawName: String): MedicineTypeSaveResult {
        val name = rawName.trim()
        if (name.isEmpty()) return MedicineTypeSaveResult.MissingName
        val normalizedName = name.lowercase(Locale.ROOT)
        return try {
            database.withTransaction {
                check(isSessionCurrent()) { "Session ended or changed" }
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
