package com.phms.app.backup

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class BackupAccountMismatch : IllegalArgumentException("Backup belongs to another account")

/**
 * DM-004/005 cryptographic building block. Not a cloud provider, and no upload is claimed.
 *
 * Envelope (big endian): PHMSBK01 magic [8] | version [4] | ownerId [8]
 * | nonce [12] | ciphertext+GCM tag [remainder].
 * Header and owner are bound as AES-GCM additional authenticated data.
 * Key is non-exportable and restricted to the current app installation.
 */
internal class EncryptedBackupCodec(private val keyAlias: String = KEY_ALIAS) {
    fun encrypt(ownerId: Long, plaintext: ByteArray): ByteArray {
        require(ownerId > 0)
        require(plaintext.size <= MAX_PLAINTEXT) { "Backup too large" }
        val cipher = Cipher.getInstance(CIPHER)
        // Android Keystore requires the provider to generate the IV for this key.
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val nonce = checkNotNull(cipher.iv) { "Backup cipher did not generate an IV" }
        check(nonce.size == NONCE_SIZE) { "Unexpected backup IV length" }
        val header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
            .put(MAGIC).putInt(VERSION).putLong(ownerId).put(nonce).array()
        cipher.updateAAD(header)
        val ciphertext = cipher.doFinal(plaintext)
        check(ciphertext.size == plaintext.size + TAG_BYTES) { "Unexpected backup ciphertext length" }
        return header + ciphertext
    }

    fun decrypt(expectedOwnerId: Long, envelope: ByteArray): ByteArray {
        require(expectedOwnerId > 0)
        require(envelope.size in (HEADER_SIZE + TAG_BYTES)..(HEADER_SIZE + MAX_PLAINTEXT + TAG_BYTES)) {
            "Invalid backup length"
        }
        val input = ByteBuffer.wrap(envelope).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(MAGIC.size).also { input.get(it) }
        require(magic.contentEquals(MAGIC)) { "Unrecognized backup" }
        require(input.int == VERSION) { "Unsupported backup version" }
        if (input.long != expectedOwnerId) throw BackupAccountMismatch()
        val nonce = ByteArray(NONCE_SIZE).also { input.get(it) }
        val key = existingKey() ?: throw IllegalStateException("Backup encryption key is unavailable")
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(envelope.copyOfRange(0, HEADER_SIZE))
        return cipher.doFinal(envelope, HEADER_SIZE, envelope.size - HEADER_SIZE)
    }

    private fun existingKey(): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(keyAlias, null) as? SecretKey
    }

    private fun getOrCreateKey(): SecretKey = synchronized(keyCreationLock) {
        existingKey()?.let { return@synchronized it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        generator.generateKey()
    }

    companion object {
        private const val KEY_ALIAS = "phms-backup-install-key-v1"
        private const val CIPHER = "AES/GCM/NoPadding"
        private const val VERSION = 1
        private const val NONCE_SIZE = 12
        private const val TAG_BITS = 128
        private const val TAG_BYTES = TAG_BITS / 8
        private const val HEADER_SIZE = 8 + 4 + 8 + NONCE_SIZE
        private const val MAX_PLAINTEXT = 32 * 1024 * 1024
        private val MAGIC = "PHMSBK01".toByteArray(Charsets.US_ASCII)
        private val keyCreationLock = Any() // Avoid replacing the alias on concurrent first use.
    }
}
