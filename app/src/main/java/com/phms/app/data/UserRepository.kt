package com.phms.app.data

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteException
import com.phms.app.validatedPhoneNumber
import com.phms.app.phoneDialingCodeForRegion
import com.phms.app.registrationPasswordError
import com.phms.app.registrationUserIdError
import com.phms.app.security.PasswordHasher
import java.security.GeneralSecurityException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// A regular class avoids a generated toString that includes credentials.
internal class RegistrationInput(
    val firstName: String,
    val lastName: String,
    val userId: String,
    val email: String,
    val phoneRegion: String,
    val phoneDialingCode: String,
    val phoneText: String,
    val password: String,
    val securityQuestion: String,
    val securityAnswer: String
)

internal sealed interface RegistrationResult {
    data class Success(val accountId: Long) : RegistrationResult
    data object DuplicateAccount : RegistrationResult
    data object InvalidInput : RegistrationResult
    data object CredentialFailure : RegistrationResult
    data object SaveFailed : RegistrationResult
}

internal class UserRepository(private val dao: UserDao) {
    suspend fun register(input: RegistrationInput): RegistrationResult {
        val userId = input.userId.trim()
        val email = input.email.trim()
        val dialingCode = phoneDialingCodeForRegion(input.phoneRegion)
        val phone = validatedPhoneNumber(input.phoneText, input.phoneRegion)
        if (
            input.firstName.isBlank() || input.lastName.isBlank() ||
            email.isBlank() || dialingCode != input.phoneDialingCode ||
            phone == null ||
            registrationUserIdError(userId) != null || registrationPasswordError(input.password) != null ||
            input.securityQuestion.isBlank() || input.securityAnswer.isBlank()
        ) {
            return RegistrationResult.InvalidInput
        }

        return try {
            val user = withContext(Dispatchers.Default) {
                val password = PasswordHasher.hash(input.password)
                val answer = PasswordHasher.hash(input.securityAnswer.trim().lowercase(Locale.ROOT))
                UserEntity(
                    firstName = input.firstName.trim(),
                    lastName = input.lastName.trim(),
                    loginId = userId,
                    loginIdKey = normalizeAccountIdentifier(userId),
                    email = email,
                    emailKey = normalizeAccountIdentifier(email),
                    phoneRegion = input.phoneRegion,
                    phoneDialingCode = input.phoneDialingCode,
                    phoneText = phone.e164,
                    phoneExtension = phone.extension,
                    passwordHash = password.hash,
                    passwordSalt = password.salt,
                    securityQuestion = input.securityQuestion,
                    securityAnswerHash = answer.hash,
                    securityAnswerSalt = answer.salt
                )
            }
            RegistrationResult.Success(dao.insert(user))
        } catch (_: SQLiteConstraintException) {
            RegistrationResult.DuplicateAccount
        } catch (_: SQLiteException) {
            RegistrationResult.SaveFailed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            RegistrationResult.SaveFailed
        } catch (_: GeneralSecurityException) {
            RegistrationResult.CredentialFailure
        }
    }
}
