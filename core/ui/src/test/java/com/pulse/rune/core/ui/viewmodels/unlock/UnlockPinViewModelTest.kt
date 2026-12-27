package com.pulse.rune.core.ui.viewmodels.unlock

import com.pulse.rune.auth.domain.AppLockManager
import com.pulse.rune.auth.domain.LockMethod
import com.pulse.rune.auth.domain.WrongPinException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakeAppLockManager(private val correctPin: String) : AppLockManager {
    private val _isSessionUnlocked = MutableStateFlow(false)
    override val isSessionUnlocked: StateFlow<Boolean> get() = _isSessionUnlocked

    override suspend fun isLockConfigured(): Boolean = true
    override suspend fun currentLockMethod(): LockMethod = LockMethod.PIN
    override suspend fun setupBiometricLock(): Result<Unit> = error("not used by UnlockPinViewModel")
    override suspend fun setupPinLock(pin: CharArray, method: LockMethod): Result<Unit> =
        error("not used by UnlockPinViewModel")

    override suspend fun unlockWithPin(pin: CharArray): Result<Unit> = if (String(pin) == correctPin) {
        _isSessionUnlocked.value = true
        Result.success(Unit)
    } else {
        Result.failure(WrongPinException())
    }

    override fun lockSession() {
        _isSessionUnlocked.value = false
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class UnlockPinViewModelTest {

    private lateinit var appLockManager: FakeAppLockManager
    private lateinit var viewModel: UnlockPinViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        appLockManager = FakeAppLockManager(correctPin = "1234")
        viewModel = UnlockPinViewModel(appLockManager)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun submit_wrongPin_showsErrorAndStaysLocked() = runTest {
        viewModel.onAction(UnlockPinAction.UpdatePin("0000"))
        viewModel.onAction(UnlockPinAction.Submit)

        assertTrue(viewModel.state.value.failed)
        assertTrue(!viewModel.state.value.unlocked)
    }

    @Test
    fun submit_correctPin_unlocksSessionAndClearsPin() = runTest {
        viewModel.onAction(UnlockPinAction.UpdatePin("1234"))
        viewModel.onAction(UnlockPinAction.Submit)

        assertTrue(viewModel.state.value.unlocked)
        assertEquals("", viewModel.state.value.pin)
    }
}
