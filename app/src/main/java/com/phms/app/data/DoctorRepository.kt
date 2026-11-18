package com.phms.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import com.phms.app.isValidPhoneNumber
import com.phms.app.phoneDialingCodeForRegion
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "doctors",
    foreignKeys = [ForeignKey(
        entity = UserEntity::class,
        parentColumns = ["id"], childColumns = ["userId"], onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("userId")]
)
internal data class DoctorEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val userId: Long,
    val name: String,
    val specialty: String? = null,
    val phone: String?,
    val email: String?,
    val phoneRegion: String? = null,
    val phoneDialingCode: String? = null
)

@Dao
internal interface DoctorDao {
    @Insert
    suspend fun insert(doctor: DoctorEntity)

    @Query("SELECT * FROM doctors WHERE userId = :userId ORDER BY name COLLATE NOCASE, id")
    fun observeForUser(userId: Long): Flow<List<DoctorEntity>>
}

internal object DoctorValidation {
    fun nameError(name: String): String? = "Enter the doctor's name".takeIf { name.isBlank() }

    fun contactError(phone: String, email: String): String? =
        "Enter a phone number or email address".takeIf { phone.isBlank() && email.isBlank() }
}

internal class DoctorRepository(private val dao: DoctorDao, private val userId: Long) {
    fun observeDoctors(): Flow<List<DoctorEntity>> = dao.observeForUser(userId)

    suspend fun add(name: String, phone: String, email: String, phoneRegion: String) {
        require(DoctorValidation.nameError(name) == null && DoctorValidation.contactError(phone, email) == null)
        val number = phone.trim().ifEmpty { null }
        require(number == null || isValidPhoneNumber(number, phoneRegion))
        val region = phoneRegion.takeIf { number != null }

        dao.insert(
            DoctorEntity(
                userId = userId,
                name = name.trim(),
                phone = number,
                email = email.trim().ifEmpty { null },
                phoneRegion = region,
                phoneDialingCode = region?.let(::phoneDialingCodeForRegion)
            )
        )
    }
}
