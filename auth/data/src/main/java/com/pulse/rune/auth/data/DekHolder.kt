package com.pulse.rune.auth.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Arrays

// Holds the PIN/pattern-unwrapped data-encryption-key in memory only, for
// as long as the app session is unlocked - never serialised, never
// persisted. Mirrors backup:core's BackupKeyHolder exactly. Biometric lock
// mode never touches this - it keeps using the existing per-operation
// Keystore+BiometricPrompt path in CipherManagerImpl unchanged.
class DekHolder {
    private val _available = MutableStateFlow(false)
    val available: StateFlow<Boolean> get() = _available

    @Volatile
    private var rawKey: ByteArray? = null

    fun unlock(rawKey: ByteArray) {
        this.rawKey = rawKey
        _available.value = true
    }

    fun lock() {
        rawKey?.let { Arrays.fill(it, 0) }
        rawKey = null
        _available.value = false
    }

    fun keyOrNull(): ByteArray? = rawKey
}
