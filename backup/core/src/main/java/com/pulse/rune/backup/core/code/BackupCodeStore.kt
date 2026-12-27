package com.pulse.rune.backup.core.code

import com.pulse.rune.auth.domain.EncryptedData
import com.pulse.rune.store.api.BackupSettings
import com.pulse.rune.store.api.StoredBackupCode
import com.pulse.rune.store.api.SyncDataStore
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets

class NoStoredBackupCodeException : Exception("No backup key is stored on this device")

// Keystore-encrypts the backup key under its own dedicated, non-biometric
// key (KeystoreBackupCodeCipher) - deliberately NOT the per-secret
// CipherManager, so a background WorkManager sync job (no Activity, no user
// present) can still read it to auto-unlock the vault. This is never the
// Argon2-derived encryption key itself - that still never persists (see
// BackupKeyHolder). encrypt/decrypt are injectable so a plain JVM unit test
// never touches the real Android Keystore.
class BackupCodeStore(
    private val syncDataStore: SyncDataStore,
    private val encrypt: (ByteArray) -> EncryptedData = KeystoreBackupCodeCipher::encrypt,
    private val decrypt: (ByteArray, ByteArray) -> ByteArray = KeystoreBackupCodeCipher::decrypt
) {

    suspend fun store(code: CharArray) {
        val bytes = code.toUtf8Bytes()
        try {
            val encrypted = encrypt(bytes)
            val settings = syncDataStore.backupSettings() ?: BackupSettings(null, null, null, null)
            syncDataStore.saveBackupSettings(
                settings.copy(storedCode = StoredBackupCode(encrypted.encryptedBody, encrypted.iv))
            )
        } finally {
            bytes.fill(0)
        }
    }

    suspend fun retrieve(): Result<CharArray> = runCatching {
        val stored = syncDataStore.backupSettings()?.storedCode ?: throw NoStoredBackupCodeException()
        val bytes = decrypt(stored.cipherText, stored.iv)
        try {
            bytes.toCharArrayUtf8()
        } finally {
            bytes.fill(0)
        }
    }

    suspend fun clear() {
        val settings = syncDataStore.backupSettings() ?: return
        syncDataStore.saveBackupSettings(settings.copy(storedCode = null))
    }

    private fun CharArray.toUtf8Bytes(): ByteArray {
        val buffer = StandardCharsets.UTF_8.encode(CharBuffer.wrap(this))
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        return bytes
    }

    private fun ByteArray.toCharArrayUtf8(): CharArray {
        val buffer = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(this))
        val chars = CharArray(buffer.remaining())
        buffer.get(chars)
        return chars
    }
}
