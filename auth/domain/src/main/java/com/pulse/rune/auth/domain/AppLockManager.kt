package com.pulse.rune.auth.domain

import kotlinx.coroutines.flow.StateFlow

enum class LockMethod { BIOMETRIC, PIN, PATTERN }

class LockAlreadyConfiguredException : Exception("A lock method is already set up on this device")
class LockNotConfiguredException : Exception("No lock method has been set up on this device")
class WrongPinException : Exception("The entered PIN/pattern does not unlock this device")

// Owns which lock method (system biometric, or a true app-own PIN/pattern)
// protects this device's vault, independent of whatever the device's own
// screen lock is. Biometric mode defers entirely to the existing
// Keystore+BiometricPrompt path in CipherManager (unchanged - still a fresh
// prompt per decrypt). PIN/pattern mode is session-based: unlockWithPin
// derives a key and keeps it available in memory (see DekHolder) until
// lockSession() is called or the process dies - never written back out.
interface AppLockManager {
    val isSessionUnlocked: StateFlow<Boolean>

    suspend fun isLockConfigured(): Boolean
    suspend fun currentLockMethod(): LockMethod?

    suspend fun setupBiometricLock(): Result<Unit>

    // [pin] is whatever the PIN/pattern screen serializes - a pattern is
    // just encoded as a CharArray of its node indices.
    suspend fun setupPinLock(pin: CharArray, method: LockMethod = LockMethod.PIN): Result<Unit>
    suspend fun unlockWithPin(pin: CharArray): Result<Unit>

    fun lockSession()
}
