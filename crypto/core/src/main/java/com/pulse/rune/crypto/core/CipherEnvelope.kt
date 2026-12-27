package com.pulse.rune.crypto.core

// Wire format for packing an iv + AES-GCM ciphertext (with its tag) into one
// blob: magic + format version + iv length + iv + ciphertext||tag. Useful
// wherever iv and ciphertext need to travel/rest as a single value (e.g. one
// Drive file per secret) - locally, iv and cipherText are more often kept as
// separate columns, so this is pack/unpack only, never how data rests on
// device by itself.
object CipherEnvelope {
    private val MAGIC = byteArrayOf('R'.code.toByte(), 'G'.code.toByte(), 'N'.code.toByte(), 'S'.code.toByte())
    private const val FORMAT_VERSION: Byte = 1

    data class Unpacked(val iv: ByteArray, val cipherTextWithTag: ByteArray)

    fun pack(iv: ByteArray, cipherTextWithTag: ByteArray): ByteArray {
        require(iv.size in 1..255) { "iv length must fit in a single byte, was ${iv.size}" }
        val out = ByteArray(MAGIC.size + 1 + 1 + iv.size + cipherTextWithTag.size)
        var offset = 0
        MAGIC.copyInto(out, offset)
        offset += MAGIC.size
        out[offset++] = FORMAT_VERSION
        out[offset++] = iv.size.toByte()
        iv.copyInto(out, offset)
        offset += iv.size
        cipherTextWithTag.copyInto(out, offset)
        return out
    }

    fun unpack(envelope: ByteArray): Unpacked {
        require(envelope.size >= MAGIC.size + 2) { "envelope too short" }
        for (i in MAGIC.indices) {
            require(envelope[i] == MAGIC[i]) { "bad envelope magic" }
        }
        var offset = MAGIC.size
        val formatVersion = envelope[offset++]
        require(formatVersion == FORMAT_VERSION) { "unsupported envelope format version $formatVersion" }
        val ivLength = envelope[offset++].toInt() and 0xFF
        require(envelope.size >= offset + ivLength) { "envelope truncated (missing iv)" }
        val iv = envelope.copyOfRange(offset, offset + ivLength)
        offset += ivLength
        val cipherTextWithTag = envelope.copyOfRange(offset, envelope.size)
        return Unpacked(iv, cipherTextWithTag)
    }
}
