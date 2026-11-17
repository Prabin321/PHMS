package com.phms.app.security

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal class CredentialHash(val hash: ByteArray, val salt: ByteArray)

internal object PasswordHasher {
    private val random = SecureRandom()

    fun hash(secret: String): CredentialHash {
        val salt = ByteArray(16).also(random::nextBytes)
        return CredentialHash(derive(secret, salt), salt)
    }

    fun verify(secret: String, credential: CredentialHash): Boolean =
        MessageDigest.isEqual(credential.hash, derive(secret, credential.salt))

    private fun derive(secret: String, salt: ByteArray): ByteArray {
        val chars = secret.toCharArray()
        val spec = PBEKeySpec(chars, salt, 120_000, 256)
        chars.fill('\u0000')
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
