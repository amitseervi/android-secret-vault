package com.pulse.rune.auth.data

import com.pulse.rune.auth.domain.CanAuthenticate
import com.pulse.rune.auth.domain.CipherManager
import com.pulse.rune.auth.domain.EncryptedData

// Used only by the background WorkManager sync job, which has no Activity
// and so can never show a BiometricPrompt. SyncEngine's pull/park path only
// ever calls encryptData (confirmed: it works entirely on already-staged or
// already-downloaded ciphertext, never re-decrypting a local secret) - so
// decryptData is never expected to run here, and deliberately errors rather
// than silently returning something misleading if that assumption breaks.
class HeadlessCipherManager(private val keystoreEncryptor: KeystoreEncryptor) : CipherManager {

    override suspend fun encryptData(data: ByteArray): EncryptedData = keystoreEncryptor.encrypt(data)

    override suspend fun decryptData(body: ByteArray, iv: ByteArray): Result<ByteArray> =
        Result.failure(UnsupportedOperationException("HeadlessCipherManager never decrypts - no user is present"))

    override suspend fun canAuthenticate(): CanAuthenticate = CanAuthenticate.YES
}
