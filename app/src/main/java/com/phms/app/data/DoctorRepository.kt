package com.phms.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import com.phms.app.validatedPhoneNumber
import com.phms.app.nationalPhoneNumber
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
    val phoneDialingCode: String? = null,
    val phoneExtension: String? = null
)

internal fun DoctorEntity.phoneForDisplay(): String? {
    val number = phone ?: return null
    val input = phoneExtension?.let { "$number ext. $it" } ?: number
    return phoneRegion?.let { nationalPhoneNumber(input, it) } ?: input
}

@Dao
internal interface DoctorDao {
    @Insert
    suspend fun insert(doctor: DoctorEntity)

    @Query("""UPDATE doctors SET name = :name, phone = :phone, email = :email,
        phoneRegion = :phoneRegion, phoneDialingCode = :phoneDialingCode,
        phoneExtension = :phoneExtension WHERE id = :id AND userId = :userId""")
    suspend fun updateOwned(
        id: Long, userId: Long, name: String, phone: String?, email: String?,
        phoneRegion: String?, phoneDialingCode: String?, phoneExtension: String?
    ): Int

    @Query("DELETE FROM doctors WHERE userId = :userId")
    suspend fun deleteOwned(userId: Long): Int

    @Query("SELECT * FROM doctors WHERE userId = :userId ORDER BY name COLLATE NOCASE, id")
    suspend fun listForUser(userId: Long): List<DoctorEntity>

    @Query("SELECT * FROM doctors WHERE id = :id AND userId = :userId")
    suspend fun findOwned(id: Long, userId: Long): DoctorEntity?

    @Query("SELECT * FROM doctors WHERE userId = :userId ORDER BY name COLLATE NOCASE, id")
    fun observeForUser(userId: Long): Flow<List<DoctorEntity>>
}

internal object DoctorValidation {
    private val emailLocalPart = Regex("""[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+""")
    private const val DOMAIN_LABEL = "[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?"
    private val emailDomain = Regex("""$DOMAIN_LABEL(?:\.$DOMAIN_LABEL)+""")

    fun nameError(name: String): String? = "Enter the doctor's name".takeIf { name.isBlank() }

    fun contactError(phone: String, email: String): String? =
        "Enter a phone number or email address".takeIf { phone.isBlank() && email.isBlank() }

    fun emailError(email: String): String? {
        val value = email.trim()
        if (value.isEmpty()) return null
        val local = value.substringBefore('@')
        val domain = value.substringAfter('@', missingDelimiterValue = "")
        val valid = emailLocalPart.matches(local) &&
            !local.startsWith('.') && !local.endsWith('.') && ".." !in local &&
            emailDomain.matches(domain)
        return "Enter a valid email address".takeUnless { valid }
    }
}

internal class DoctorRepository(
    private val dao: DoctorDao,
    private val userId: Long,
    private val isSessionCurrent: () -> Boolean = { true }
) {
    fun observeDoctors(): Flow<List<DoctorEntity>> = dao.observeForUser(userId)

    suspend fun edit(id: Long, name: String, phone: String, email: String, phoneRegion: String): Boolean {
        require(
            DoctorValidation.nameError(name) == null &&
                DoctorValidation.contactError(phone, email) == null &&
                DoctorValidation.emailError(email) == null
        )
        val number = if (phone.isBlank()) null else requireNotNull(validatedPhoneNumber(phone, phoneRegion))
        val region = phoneRegion.takeIf { number != null }
        check(isSessionCurrent()) { "Session ended or changed" }
        return dao.updateOwned(
            id = id, userId = userId, name = name.trim(),
            phone = number?.e164, email = email.trim().ifEmpty { null },
            phoneRegion = region, phoneDialingCode = region?.let(::phoneDialingCodeForRegion),
            phoneExtension = number?.extension
        ) == 1
    }

    suspend fun findOwned(id: Long): DoctorEntity? = dao.findOwned(id, userId)

    suspend fun add(name: String, phone: String, email: String, phoneRegion: String) {
        require(
            DoctorValidation.nameError(name) == null &&
                DoctorValidation.contactError(phone, email) == null &&
                DoctorValidation.emailError(email) == null
        )
        val number = if (phone.isBlank()) null else requireNotNull(validatedPhoneNumber(phone, phoneRegion))
        val region = phoneRegion.takeIf { number != null }

        check(isSessionCurrent()) { "Session ended or changed" }
        dao.insert(
            DoctorEntity(
                userId = userId,
                name = name.trim(),
                phone = number?.e164,
                email = email.trim().ifEmpty { null },
                phoneRegion = region,
                phoneDialingCode = region?.let(::phoneDialingCodeForRegion),
                phoneExtension = number?.extension
            )
        )
    }
}
