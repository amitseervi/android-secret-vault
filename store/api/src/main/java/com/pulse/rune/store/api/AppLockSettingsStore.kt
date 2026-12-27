package com.pulse.rune.store.api

// Persists the app's own lock configuration (biometric vs PIN/pattern) and,
// for PIN/pattern, an opaque JSON blob holding the Argon2 salt/params, the
// wrapped data-encryption-key, and a password verifier - all serialized and
// interpreted entirely by auth:data (crypto specifics). This store only
// ever handles opaque strings, same separation of concerns as SyncDataStore
// does for the backup code.
interface AppLockSettingsStore {
    suspend fun lockMethod(): String?
    suspend fun saveLockMethod(method: String)

    suspend fun pinMetaJson(): String?
    suspend fun savePinMetaJson(json: String)

    suspend fun clearAppLock()
}
