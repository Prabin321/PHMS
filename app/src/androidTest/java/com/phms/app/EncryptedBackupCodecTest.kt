package com.phms.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.backup.EncryptedBackupCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EncryptedBackupCodecTest {
    private val codec = EncryptedBackupCodec()

    @Test
    fun roundTripEncryptsBeforeLeavingTheDevice() {
        val plain = "Doctor record in an owned backup".toByteArray(Charsets.UTF_8)
        val encrypted = codec.encrypt(101L, plain)
        assertFalse(encrypted.contentEquals(plain))
        assertArrayEquals(plain, codec.decrypt(101L, encrypted))
    }

    @Test
    fun rejectsAnotherAccountEvenWithTheSameInstallationKey() {
        val encrypted = codec.encrypt(101L, "Private".toByteArray())
        assertThrows(IllegalArgumentException::class.java) {
            codec.decrypt(102L, encrypted)
        }
    }

    @Test
    fun rejectsTamperedCiphertext() {
        val encrypted = codec.encrypt(101L, "Sensitive record".toByteArray())
        val tampered = encrypted.clone()
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 0x01).toByte()
        assertThrows(javax.crypto.AEADBadTagException::class.java) {
            codec.decrypt(101L, tampered)
        }
    }

    @Test
    fun rejectsInvalidVersionBeforeAttemptingDecryption() {
        val encrypted = codec.encrypt(101L, "Test".toByteArray())
        val tampered = encrypted.clone()
        tampered[11] = 2
        assertThrows(IllegalArgumentException::class.java) {
            codec.decrypt(101L, tampered)
        }
    }
}
