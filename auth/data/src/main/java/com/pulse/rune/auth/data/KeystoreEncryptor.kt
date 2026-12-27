package com.pulse.rune.auth.data

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.pulse.rune.auth.domain.EncryptedData
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

// The one Keystore operation on the per-secret key that never needs
// biometric/PIN presence: encrypting with it. Extracted out of
// CipherManagerImpl (which also owns the biometric-gated decrypt path, and
// so needs a FragmentActivity) so a background WorkManager job - which has
// no Activity at all - can still encrypt pulled-down secret bodies exactly
// the way the foreground app would, under the same Keystore alias.
class KeystoreEncryptor {

    private val keyAlias = resolveKeyAlias()

    // The key is created on first use, never at construction: in release
    // builds it requires user authentication, which Android refuses to set
    // up on a device without a secure lock screen (IllegalStateException).
    // Creating it eagerly here crashed the app at startup on such devices -
    // including PIN-mode users, who never need this key at all.
    fun encrypt(data: ByteArray): EncryptedData {
        generateKey(keyAlias)
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getSecretKey(keyAlias))
        return EncryptedData(cipher.doFinal(data), cipher.iv)
    }

    companion object {
        const val KEY_STORE_PROVIDER = "AndroidKeyStore"

        // Keys created before device-credential support are bound to strong biometrics only and
        // cannot be changed in place, so they keep working under the original alias.
        const val LEGACY_KEY_ALIAS = "rignis_secure_key"
        const val CREDENTIAL_KEY_ALIAS = "rignis_secure_key_v2"
        const val CIPHER_TRANSFORMATION =
            KeyProperties.KEY_ALGORITHM_AES + "/" + KeyProperties.BLOCK_MODE_GCM + "/" + KeyProperties.ENCRYPTION_PADDING_NONE

        fun getSecretKey(alias: String): SecretKey? {
            val keyStore = KeyStore.getInstance(KEY_STORE_PROVIDER)
            keyStore.load(null)
            if (!keyStore.containsAlias(alias)) {
                return null
            }
            return keyStore.getKey(alias, null) as SecretKey
        }

        /**
         * Fresh installs on API 30+ get a key that also accepts the device PIN/pattern/password,
         * so users who cannot enroll a fingerprint can still unlock. Everyone else keeps the
         * strong-biometric-only key.
         */
        fun resolveKeyAlias(): String {
            if (getSecretKey(LEGACY_KEY_ALIAS) != null) return LEGACY_KEY_ALIAS
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                CREDENTIAL_KEY_ALIAS
            } else {
                LEGACY_KEY_ALIAS
            }
        }

        fun generateKey(alias: String) {
            val existingKey = getSecretKey(alias)
            if (existingKey != null) {
                return
            }

            val keyGen = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, KEY_STORE_PROVIDER
            )
            val specBuilder = KeyGenParameterSpec.Builder(
                alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)

            if (BuildConfig.DEBUG) {
                // Debug builds skip biometric enforcement on the key itself so
                // automated tools can exercise the unlock/view flow without a
                // real fingerprint. Never true for release builds.
                specBuilder.setUserAuthenticationRequired(false)
            } else {
                specBuilder.setUserAuthenticationRequired(true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val authType = if (alias == CREDENTIAL_KEY_ALIAS) {
                        KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
                    } else {
                        KeyProperties.AUTH_BIOMETRIC_STRONG
                    }
                    specBuilder.setUserAuthenticationParameters(0, authType)
                } else {
                    specBuilder.setUserAuthenticationValidityDurationSeconds(0)
                }
            }

            keyGen.init(specBuilder.build())
            keyGen.generateKey()
        }
    }
}
