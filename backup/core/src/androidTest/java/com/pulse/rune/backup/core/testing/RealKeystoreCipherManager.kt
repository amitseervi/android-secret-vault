package com.pulse.rune.backup.core.testing

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.pulse.rune.auth.domain.CanAuthenticate
import com.pulse.rune.auth.domain.CipherManager
import com.pulse.rune.auth.domain.EncryptedData
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

// Test-only CipherManager: real AES-GCM via a dedicated, non-biometric
// Android Keystore alias - a genuine encrypt+decrypt round trip with no
// BiometricPrompt/FragmentActivity involved, so instrumented tests can
// exercise previewConflict/resolveIssue(ACCEPT_LOCAL) (which both actually
// decrypt local content) headlessly. auth:data's real CipherManagerImpl is
// what ships; this never does. [keyAlias] should be unique per simulated
// "device" in a test so two device rigs never share Keystore material.
class RealKeystoreCipherManager(private val keyAlias: String) : CipherManager {

    init {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (!keyStore.containsAlias(keyAlias)) {
            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            keyGen.init(
                KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setUserAuthenticationRequired(false)
                    .build()
            )
            keyGen.generateKey()
        }
    }

    private fun secretKey() =
        KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }.getKey(keyAlias, null)

    override suspend fun encryptData(data: ByteArray): EncryptedData {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        return EncryptedData(cipher.doFinal(data), cipher.iv)
    }

    override suspend fun decryptData(body: ByteArray, iv: ByteArray): Result<ByteArray> = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        cipher.doFinal(body)
    }

    override suspend fun canAuthenticate(): CanAuthenticate = CanAuthenticate.YES

    private companion object {
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION =
            KeyProperties.KEY_ALGORITHM_AES + "/" + KeyProperties.BLOCK_MODE_GCM + "/" + KeyProperties.ENCRYPTION_PADDING_NONE
    }
}
