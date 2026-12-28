package com.pulse.rune.auth.data

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.pulse.rune.auth.domain.EncryptedData
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

// Hybrid (envelope) encryption of secret bodies:
//
//   - a fresh random AES-256 key (DEK) encrypts each body with AES-GCM;
//   - the DEK is wrapped with an RSA-2048 public key (OAEP) from the Keystore.
//
// Only the private key is user-authentication-gated, so *writing* needs no
// biometric/PIN presence (a background WorkManager job with no Activity can
// encrypt pulled-down secrets) while *reading* needs the user: one
// BiometricPrompt unwraps the DEK. A symmetric Keystore key can't do this -
// per-use auth applies to its encrypt operation too.
//
// Stored form: body = AES-GCM ciphertext, iv = [VERSION][12-byte GCM IV][wrapped DEK].
// Rows written before this scheme have a bare 12-byte IV and are decrypted
// with the legacy AES Keystore key (see CipherManagerImpl).
class KeystoreEncryptor {

    // The key pair is created on first use, never at construction: in release
    // builds it requires user authentication, which Android refuses to set
    // up on a device without a secure lock screen (IllegalStateException).
    // Creating it eagerly crashed the app at startup on such devices -
    // including PIN-mode users, who never need this key at all.
    fun encrypt(data: ByteArray): EncryptedData {
        ensureKeyPair()
        val dek = ByteArray(DEK_LENGTH_BYTES).also { SecureRandom().nextBytes(it) }
        try {
            val aes = Cipher.getInstance(CIPHER_TRANSFORMATION)
            aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(dek, KeyProperties.KEY_ALGORITHM_AES))
            val body = aes.doFinal(data)

            val rsa = Cipher.getInstance(RSA_TRANSFORMATION)
            rsa.init(Cipher.ENCRYPT_MODE, publicKey(), OAEP_SPEC)
            return EncryptedData(body, packHeader(aes.iv, rsa.doFinal(dek)))
        } finally {
            dek.fill(0)
        }
    }

    // RSA cipher, initialised for unwrapping, that must be handed to a
    // BiometricPrompt CryptoObject before doFinal (release builds).
    fun newUnwrapCipher(): Cipher {
        val cipher = Cipher.getInstance(RSA_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, privateKey(), OAEP_SPEC)
        return cipher
    }

    private fun ensureKeyPair() {
        val keyStore = loadKeyStore()
        if (!keyStore.containsAlias(KEY_PAIR_ALIAS)) generateKeyPair()
    }

    private fun publicKey(): PublicKey {
        val stored = loadKeyStore().getCertificate(KEY_PAIR_ALIAS).publicKey
        // Re-create as a plain software key: the Keystore-backed object would
        // route the encrypt through the (auth-gated) Keystore on some devices.
        return KeyFactory.getInstance(stored.algorithm).generatePublic(X509EncodedKeySpec(stored.encoded))
    }

    private fun privateKey(): PrivateKey =
        loadKeyStore().getKey(KEY_PAIR_ALIAS, null) as PrivateKey

    private fun generateKeyPair() {
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, KEY_STORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(KEY_PAIR_ALIAS, KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(RSA_KEY_SIZE)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            // SHA-1 is the MGF1 digest Keystore always uses for OAEP.
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)

        if (BuildConfig.DEBUG) {
            // Debug builds skip biometric enforcement on the key itself so
            // automated tools can exercise the unlock/view flow without a
            // real fingerprint. Never true for release builds.
            spec.setUserAuthenticationRequired(false)
        } else {
            spec.setUserAuthenticationRequired(true)
            // Enrolling a new fingerprint must not destroy the key: it would
            // make every stored secret permanently unreadable.
            spec.setInvalidatedByBiometricEnrollment(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                spec.setUserAuthenticationParameters(
                    0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
                )
            } else {
                spec.setUserAuthenticationValidityDurationSeconds(0)
            }
        }
        generator.initialize(spec.build())
        generator.generateKeyPair()
    }

    companion object {
        const val KEY_STORE_PROVIDER = "AndroidKeyStore"

        // Hybrid scheme key pair.
        const val KEY_PAIR_ALIAS = "vault_rsa_key_v3"

        // Legacy symmetric keys: only used to read rows written before the
        // hybrid scheme. Keys created before device-credential support are
        // bound to strong biometrics only and cannot be changed in place, so
        // they keep working under the original alias.
        const val LEGACY_KEY_ALIAS = "rignis_secure_key"
        const val CREDENTIAL_KEY_ALIAS = "rignis_secure_key_v2"

        const val CIPHER_TRANSFORMATION =
            KeyProperties.KEY_ALGORITHM_AES + "/" + KeyProperties.BLOCK_MODE_GCM + "/" + KeyProperties.ENCRYPTION_PADDING_NONE
        const val RSA_TRANSFORMATION = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"

        private const val RSA_KEY_SIZE = 2048
        private const val DEK_LENGTH_BYTES = 32
        const val GCM_IV_LENGTH_BYTES = 12
        const val GCM_TAG_BITS = 128
        private const val HEADER_VERSION: Byte = 2

        private val OAEP_SPEC = OAEPParameterSpec(
            "SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT
        )

        private fun loadKeyStore(): KeyStore =
            KeyStore.getInstance(KEY_STORE_PROVIDER).apply { load(null) }

        private fun packHeader(iv: ByteArray, wrappedDek: ByteArray): ByteArray =
            byteArrayOf(HEADER_VERSION) + iv + wrappedDek

        class Header(val iv: ByteArray, val wrappedDek: ByteArray)

        // Legacy rows carry just the 12-byte GCM IV.
        fun isHybrid(iv: ByteArray): Boolean =
            iv.size > GCM_IV_LENGTH_BYTES && iv[0] == HEADER_VERSION

        fun unpackHeader(header: ByteArray): Header = Header(
            iv = header.copyOfRange(1, 1 + GCM_IV_LENGTH_BYTES),
            wrappedDek = header.copyOfRange(1 + GCM_IV_LENGTH_BYTES, header.size),
        )

        fun openBody(dek: ByteArray, iv: ByteArray, body: ByteArray): ByteArray {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(dek, KeyProperties.KEY_ALGORITHM_AES),
                javax.crypto.spec.GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            return cipher.doFinal(body)
        }

        fun getSecretKey(alias: String): SecretKey? {
            val keyStore = loadKeyStore()
            if (!keyStore.containsAlias(alias)) {
                return null
            }
            return keyStore.getKey(alias, null) as SecretKey
        }

        /** Which legacy AES key (if any) older rows were encrypted under. */
        fun resolveKeyAlias(): String {
            if (getSecretKey(LEGACY_KEY_ALIAS) != null) return LEGACY_KEY_ALIAS
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                CREDENTIAL_KEY_ALIAS
            } else {
                LEGACY_KEY_ALIAS
            }
        }
    }
}
