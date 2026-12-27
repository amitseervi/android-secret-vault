package com.pulse.rune.backup.core.code

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.pulse.rune.auth.domain.EncryptedData
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// A dedicated Keystore key for the stored backup code only, separate from
// the per-secret key in auth:data - deliberately has no biometric/device-
// credential gate, so a background WorkManager sync job with no user
// present can still read it to auto-unlock the vault. Still hardware-backed
// and device-bound; it just has no presence requirement. This is a
// deliberate, scoped security reduction traded for automatic background
// sync (see the project plan's Context section) - the vault's own
// encryption key (Argon2/DEK/Keystore-per-secret) is never weakened by this.
internal object KeystoreBackupCodeCipher {
    private const val KEY_STORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "rignis_backup_code_key"
    private const val CIPHER_TRANSFORMATION =
        KeyProperties.KEY_ALGORITHM_AES + "/" + KeyProperties.BLOCK_MODE_GCM + "/" + KeyProperties.ENCRYPTION_PADDING_NONE

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEY_STORE_PROVIDER)
        keyStore.load(null)
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEY_STORE_PROVIDER)
        keyGen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(false)
                .build()
        )
        return keyGen.generateKey()
    }

    fun encrypt(data: ByteArray): EncryptedData {
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        return EncryptedData(cipher.doFinal(data), cipher.iv)
    }

    fun decrypt(body: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(body)
    }
}
