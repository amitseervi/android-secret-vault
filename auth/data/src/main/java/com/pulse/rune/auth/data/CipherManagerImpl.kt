package com.pulse.rune.auth.data

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import com.pulse.rune.auth.data.KeystoreEncryptor.Companion.CIPHER_TRANSFORMATION
import com.pulse.rune.auth.data.KeystoreEncryptor.Companion.CREDENTIAL_KEY_ALIAS
import com.pulse.rune.auth.data.KeystoreEncryptor.Companion.getSecretKey
import com.pulse.rune.auth.data.KeystoreEncryptor.Companion.resolveKeyAlias
import com.pulse.rune.auth.domain.AppLockManager
import com.pulse.rune.auth.domain.CanAuthenticate
import com.pulse.rune.auth.domain.CipherManager
import com.pulse.rune.auth.domain.EncryptedData
import com.pulse.rune.auth.domain.LockMethod
import com.pulse.rune.common.ExecutorFactory
import com.pulse.rune.common.callbackToSuspend
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec


class CipherManagerImpl(
    private val executorFactory: ExecutorFactory,
    private val activity: FragmentActivity,
    private val appLockManager: AppLockManager,
    private val dekHolder: DekHolder,
    private val keystoreEncryptor: KeystoreEncryptor
) : CipherManager {

    private val keyAlias = resolveKeyAlias()

    // DEVICE_CREDENTIAL with a CryptoObject is only supported on API 30+.
    private val authenticators =
        if (keyAlias == CREDENTIAL_KEY_ALIAS) BIOMETRIC_STRONG or DEVICE_CREDENTIAL else BIOMETRIC_STRONG

    // PIN/pattern mode uses the session-unlocked DEK directly (plain AES-GCM,
    // no Keystore/biometric involved) instead of the per-operation Keystore
    // key below - biometric mode is entirely unchanged by this branch.
    private suspend fun usesPinDek(): Boolean =
        when (appLockManager.currentLockMethod()) {
            LockMethod.PIN, LockMethod.PATTERN -> true
            else -> false
        }

    override suspend fun encryptData(data: ByteArray): EncryptedData {
        if (usesPinDek()) {
            val dek = dekHolder.keyOrNull() ?: error("PIN session is locked")
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(dek, "AES"))
            return EncryptedData(cipher.doFinal(data), cipher.iv)
        }

        return keystoreEncryptor.encrypt(data)
    }

    override suspend fun decryptData(
        body: ByteArray,
        iv: ByteArray,
    ): Result<ByteArray> {
        if (usesPinDek()) {
            val dek = dekHolder.keyOrNull() ?: return Result.failure(IllegalStateException("PIN session is locked"))
            return try {
                val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(dek, "AES"), GCMParameterSpec(128, iv))
                Result.success(cipher.doFinal(body))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        if (BuildConfig.DEBUG) {
            // The key generated for debug builds has no biometric requirement,
            // so decryption can happen directly without a BiometricPrompt.
            return try {
                val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, getSecretKey(keyAlias), GCMParameterSpec(128, iv))
                Result.success(cipher.doFinal(body))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        return try {
            callbackToSuspend { onSuccess, onError ->
                decryptDataInternal(body, iv, { decrypted ->
                    onSuccess(Result.success(decrypted))
                }, { exception ->
                    onError(exception)
                })
            }
        } catch (e: Exception) {
            return Result.failure(e)
        }
    }
    private fun decryptDataInternal(
        body: ByteArray, iv: ByteArray, onSuccess: (ByteArray) -> Unit, onError: (Throwable) -> Unit
    ) {
        val prompt = BiometricPrompt(
            activity,
            executorFactory.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val cipher = result.cryptoObject?.cipher
                    if (cipher == null) {
                        onError(RuntimeException("Unknown exception - 01"))
                        return
                    }
                    try {
                        onSuccess(cipher.doFinal(body))
                    } catch (e: Exception) {
                        onError(e)
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    System.out.println("amittest -- on authentication error");
                    onError(RuntimeException("$errorCode - $errString"))
                }
            })

        val infoBuilder = BiometricPrompt.PromptInfo.Builder().setTitle("Unlock Secure Login")
            .setAllowedAuthenticators(authenticators)
            .setDescription("Authenticate to continue")
        // A negative button is not allowed when device credential is an accepted authenticator.
        if (authenticators and DEVICE_CREDENTIAL == 0) {
            infoBuilder.setNegativeButtonText("Negative")
        }
        val info = infoBuilder.build()

        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        val spec = GCMParameterSpec(128, iv)
        cipher.init(Cipher.DECRYPT_MODE, getSecretKey(keyAlias), spec)
        prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    override suspend fun canAuthenticate(): CanAuthenticate {
        // PIN/pattern mode is gated by the app's own onboarding/unlock
        // screens, not system biometric hardware - this check is moot there.
        if (usesPinDek()) return CanAuthenticate.YES

        val biometricManager = BiometricManager.from(activity)
        return when (biometricManager.canAuthenticate(authenticators)) {
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> CanAuthenticate.HW_UNAVAILABLE
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> CanAuthenticate.NOT_ENROLLED
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> CanAuthenticate.NO_HARDWARE
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> CanAuthenticate.UPDATE_REQUIRED
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED -> CanAuthenticate.NOT_SUPPORTED
            BiometricManager.BIOMETRIC_SUCCESS -> CanAuthenticate.YES
            else -> CanAuthenticate.UNKNOWN
        }
    }
}