package com.pulse.rune.crypto.core

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
private const val GCM_TAG_BITS = 128
private const val IV_LENGTH_BYTES = 12

// AES-256-GCM under a caller-supplied key (e.g. Argon2-derived from a
// backup code or a PIN) - independent of the on-device Keystore key
// (auth:data's CipherManagerImpl), since Keystore keys are hardware-bound
// and can never leave the device or be reconstructed from a password alone.
//
// The AAD binds each ciphertext to "contextId|contextVersion": this stops a
// corrupted or malicious write from grafting one piece of ciphertext onto
// another id, or replaying an old version under a new version number - the
// GCM tag check fails instead of silently decrypting the wrong thing.
// Callers choose what contextId/contextVersion mean for their own use case
// (e.g. a secret's id+version for backup blobs, a fixed id+epoch for a
// key-wrapping use case).
class AesGcmCipher(private val key: SecretKeySpec) {

    data class Sealed(val iv: ByteArray, val cipherText: ByteArray)

    fun seal(contextId: String, contextVersion: Long, plaintext: ByteArray): Sealed {
        val iv = ByteArray(IV_LENGTH_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad(contextId, contextVersion))
        return Sealed(iv, cipher.doFinal(plaintext))
    }

    fun open(contextId: String, contextVersion: Long, iv: ByteArray, cipherText: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad(contextId, contextVersion))
        return cipher.doFinal(cipherText)
    }

    private fun aad(contextId: String, contextVersion: Long): ByteArray = "$contextId|$contextVersion".toByteArray()

    companion object {
        fun keyFrom(rawKey: ByteArray): SecretKeySpec = SecretKeySpec(rawKey, "AES")
    }
}
