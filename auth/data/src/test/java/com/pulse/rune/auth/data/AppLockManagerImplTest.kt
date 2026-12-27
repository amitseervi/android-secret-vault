package com.pulse.rune.auth.data

import com.pulse.rune.auth.domain.LockAlreadyConfiguredException
import com.pulse.rune.auth.domain.LockMethod
import com.pulse.rune.auth.domain.LockNotConfiguredException
import com.pulse.rune.auth.domain.WrongPinException
import com.pulse.rune.crypto.core.DerivedKey
import com.pulse.rune.crypto.core.KdfParams
import com.pulse.rune.store.api.AppLockSettingsStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Deterministic per (pin, salt) - "correct PIN" reproduces the same key
// bytes, "wrong PIN" reliably produces different ones, without touching the
// real Argon2 JNI implementation (can't load in a plain JVM unit test).
private fun fakeDeriveKey(pin: CharArray, params: KdfParams): DerivedKey {
    val material = (String(pin) + params.salt.joinToString(",")).toByteArray()
    val key = ByteArray(32) { material[it % material.size] }
    return DerivedKey(key, params)
}

private class FakeAppLockSettingsStore : AppLockSettingsStore {
    var method: String? = null
    var pinMeta: String? = null

    override suspend fun lockMethod(): String? = method
    override suspend fun saveLockMethod(method: String) {
        this.method = method
    }

    override suspend fun pinMetaJson(): String? = pinMeta
    override suspend fun savePinMetaJson(json: String) {
        pinMeta = json
    }

    override suspend fun clearAppLock() {
        method = null
        pinMeta = null
    }
}

class AppLockManagerImplTest {

    private lateinit var settingsStore: FakeAppLockSettingsStore
    private lateinit var dekHolder: DekHolder
    private lateinit var manager: AppLockManagerImpl

    @Before
    fun setUp() {
        settingsStore = FakeAppLockSettingsStore()
        dekHolder = DekHolder()
        manager = AppLockManagerImpl(settingsStore, dekHolder, deriveKey = ::fakeDeriveKey)
    }

    @Test
    fun isLockConfigured_initiallyFalse() = runTest {
        assertFalse(manager.isLockConfigured())
        assertNull(manager.currentLockMethod())
    }

    @Test
    fun setupBiometricLock_marksConfiguredWithoutTouchingDekHolder() = runTest {
        manager.setupBiometricLock().getOrThrow()

        assertTrue(manager.isLockConfigured())
        assertEquals(LockMethod.BIOMETRIC, manager.currentLockMethod())
        assertFalse(dekHolder.available.value)
    }

    @Test
    fun setupBiometricLock_calledTwice_fails() = runTest {
        manager.setupBiometricLock().getOrThrow()

        val error = manager.setupBiometricLock().exceptionOrNull()

        assertTrue(error is LockAlreadyConfiguredException)
    }

    @Test
    fun setupPinLock_unlocksSessionImmediately() = runTest {
        manager.setupPinLock("1234".toCharArray()).getOrThrow()

        assertTrue(manager.isLockConfigured())
        assertEquals(LockMethod.PIN, manager.currentLockMethod())
        assertTrue(dekHolder.available.value)
    }

    @Test
    fun setupPinLock_calledTwice_fails() = runTest {
        manager.setupPinLock("1234".toCharArray()).getOrThrow()

        val error = manager.setupPinLock("5678".toCharArray()).exceptionOrNull()

        assertTrue(error is LockAlreadyConfiguredException)
    }

    @Test
    fun unlockWithPin_correctPin_unlocksTheSameDekSetupProduced() = runTest {
        manager.setupPinLock("1234".toCharArray()).getOrThrow()
        val dekFromSetup = dekHolder.keyOrNull()!!.copyOf()
        dekHolder.lock()

        manager.unlockWithPin("1234".toCharArray()).getOrThrow()

        assertTrue(dekHolder.available.value)
        assertEquals(dekFromSetup.toList(), dekHolder.keyOrNull()!!.toList())
    }

    @Test
    fun unlockWithPin_wrongPin_failsWithWrongPinException() = runTest {
        manager.setupPinLock("1234".toCharArray()).getOrThrow()
        dekHolder.lock()

        val error = manager.unlockWithPin("0000".toCharArray()).exceptionOrNull()

        assertTrue(error is WrongPinException)
        assertFalse(dekHolder.available.value)
    }

    @Test
    fun unlockWithPin_noLockConfigured_failsWithLockNotConfiguredException() = runTest {
        val error = manager.unlockWithPin("1234".toCharArray()).exceptionOrNull()

        assertTrue(error is LockNotConfiguredException)
    }

    @Test
    fun lockSession_wipesDekAndFlipsAvailableToFalse() = runTest {
        manager.setupPinLock("1234".toCharArray()).getOrThrow()

        manager.lockSession()

        assertFalse(dekHolder.available.value)
        assertNull(dekHolder.keyOrNull())
    }
}
