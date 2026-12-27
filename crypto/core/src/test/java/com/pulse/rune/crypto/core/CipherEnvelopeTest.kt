package com.pulse.rune.crypto.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CipherEnvelopeTest {

    @Test
    fun packThenUnpack_roundTripsIvAndCipherText() {
        val iv = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
        val cipherText = "not-really-ciphertext-but-arbitrary-bytes".toByteArray()

        val envelope = CipherEnvelope.pack(iv, cipherText)
        val unpacked = CipherEnvelope.unpack(envelope)

        assertArrayEquals(iv, unpacked.iv)
        assertArrayEquals(cipherText, unpacked.cipherTextWithTag)
    }

    @Test
    fun unpack_rejectsBadMagic() {
        val envelope = CipherEnvelope.pack(ByteArray(12), byteArrayOf(1, 2, 3))
        envelope[0] = envelope[0].inc()

        assertThrows(IllegalArgumentException::class.java) {
            CipherEnvelope.unpack(envelope)
        }
    }

    @Test
    fun unpack_rejectsEnvelopeTruncatedWithinTheIv() {
        val envelope = CipherEnvelope.pack(ByteArray(12), byteArrayOf(1, 2, 3, 4, 5))

        // 6-byte header + a 12-byte iv means anything shorter than 18 bytes
        // has been cut short inside the iv itself.
        assertThrows(IllegalArgumentException::class.java) {
            CipherEnvelope.unpack(envelope.copyOf(10))
        }
    }

    @Test
    fun unpack_rejectsTooShortInput() {
        assertThrows(IllegalArgumentException::class.java) {
            CipherEnvelope.unpack(byteArrayOf(1, 2, 3))
        }
    }
}
