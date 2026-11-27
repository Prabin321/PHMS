package com.phms.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.backup.EncryptedBackupCodec
import java.nio.ByteBuffer
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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
    fun encryptingTheSameDataTwiceUsesDistinctIvsInTheVersionOneEnvelope() {
        val plain = "Fictional backup".toByteArray()
        val first = codec.encrypt(101L, plain)
        val second = EncryptedBackupCodec().encrypt(101L, plain)
        fun storedIv(envelope: ByteArray): ByteArray {
            val header = ByteBuffer.wrap(envelope)
            val magic = ByteArray(8).also { header.get(it) }
            assertArrayEquals("PHMSBK01".toByteArray(Charsets.US_ASCII), magic)
            assertEquals(1, header.int)
            assertEquals(101L, header.long)
            val iv = ByteArray(12).also { header.get(it) }
            assertEquals(plain.size + 16, header.remaining())
            return iv
        }
        assertFalse(storedIv(first).contentEquals(storedIv(second)))
        assertArrayEquals(plain, codec.decrypt(101L, first))
        assertArrayEquals(plain, codec.decrypt(101L, second))
    }

    @Test
    fun rejectsMalformedAndTruncatedEnvelopes() {
        val encrypted = codec.encrypt(101L, "Fictional backup".toByteArray())
        val wrongMagic = encrypted.clone().also { it[0] = 0 }
        assertThrows(IllegalArgumentException::class.java) { codec.decrypt(101L, wrongMagic) }
        val tooShortForTag = encrypted.copyOf(8 + 4 + 8 + 12 + 15)
        assertThrows(IllegalArgumentException::class.java) { codec.decrypt(101L, tooShortForTag) }
        val truncated = encrypted.copyOf(encrypted.size - 1)
        assertThrows(AEADBadTagException::class.java) { codec.decrypt(101L, truncated) }
    }

    @Test
    fun changingTheOwnerHeaderCannotBypassAuthentication() {
        val encrypted = codec.encrypt(101L, "Fictional backup".toByteArray())
        ByteBuffer.wrap(encrypted).putLong(8 + 4, 102L)
        assertThrows(AEADBadTagException::class.java) { codec.decrypt(102L, encrypted) }
    }

    @Test
    fun concurrentFirstUseSharesOneKeyAndLosingItCannotRecoverEitherBackup() {
        val alias = "phms-backup-test-${UUID.randomUUID()}"
        fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        keyStore().deleteEntry(alias)
        assertFalse(keyStore().containsAlias(alias))
        val executor = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val samples = listOf("Fictional first backup".toByteArray(), "Fictional second backup".toByteArray())
        try {
            val tasks = samples.map { plain ->
                executor.submit<ByteArray> {
                    val isolatedCodec = EncryptedBackupCodec(alias)
                    ready.countDown()
                    check(start.await(10, TimeUnit.SECONDS))
                    isolatedCodec.encrypt(101L, plain)
                }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            start.countDown()
            val envelopes = tasks.map { it.get(30, TimeUnit.SECONDS) }
            val isolatedCodec = EncryptedBackupCodec(alias)
            assertTrue(keyStore().containsAlias(alias))
            for ((plain, envelope) in samples.zip(envelopes)) {
                assertArrayEquals(plain, isolatedCodec.decrypt(101L, envelope))
            }
            assertFalse(envelopes[0].copyOfRange(20, 32).contentEquals(envelopes[1].copyOfRange(20, 32)))

            keyStore().deleteEntry(alias)
            for (envelope in envelopes) {
                assertThrows(IllegalStateException::class.java) { isolatedCodec.decrypt(101L, envelope) }
                assertFalse(keyStore().containsAlias(alias))
            }
            // A later backup can create a new key, but it cannot authenticate either old envelope.
            val newEnvelope = isolatedCodec.encrypt(101L, samples.first())
            assertArrayEquals(samples.first(), isolatedCodec.decrypt(101L, newEnvelope))
            for (envelope in envelopes) {
                assertThrows(AEADBadTagException::class.java) { isolatedCodec.decrypt(101L, envelope) }
            }
        } finally {
            executor.shutdownNow()
            try {
                assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS))
            } finally {
                keyStore().deleteEntry(alias)
            }
        }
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
        assertThrows(AEADBadTagException::class.java) {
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
