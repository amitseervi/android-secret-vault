package com.rignis.core.ui.viewmodels.onboarding

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.rignis.auth.domain.AppLockManager
import com.rignis.auth.domain.CanAuthenticate
import com.rignis.auth.domain.CipherManager
import com.rignis.auth.domain.EncryptedData
import com.rignis.auth.domain.LockMethod
import com.rignis.backup.api.BackupAuthHost
import com.rignis.backup.api.BackupManager
import com.rignis.backup.api.BackupState
import com.rignis.backup.api.ConflictPreview
import com.rignis.backup.api.ConflictResolution
import com.rignis.backup.api.SyncIssue
import com.rignis.backup.api.SyncReport
import com.rignis.backup.api.SyncStatus
import com.rignis.backup.api.SyncTrigger
import com.rignis.backup.api.WrongBackupPasswordException
import com.rignis.mysecret.analytics.api.Analytics
import com.rignis.mysecret.analytics.api.AnalyticsEvent
import com.rignis.mysecret.analytics.api.ParamBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakeAppLockManager : AppLockManager {
    private val _isSessionUnlocked = MutableStateFlow(false)
    override val isSessionUnlocked: StateFlow<Boolean> get() = _isSessionUnlocked
    var configured = false

    override suspend fun isLockConfigured(): Boolean = configured
    override suspend fun currentLockMethod(): LockMethod? = if (configured) LockMethod.BIOMETRIC else null

    override suspend fun setupBiometricLock(): Result<Unit> {
        configured = true
        return Result.success(Unit)
    }

    override suspend fun setupPinLock(pin: CharArray, method: LockMethod): Result<Unit> {
        configured = true
        return Result.success(Unit)
    }

    override suspend fun unlockWithPin(pin: CharArray): Result<Unit> = Result.success(Unit)
    override fun lockSession() {}
}

// A fresh vault is "minted" the first time its alias is linked with no
// matching entry yet - mirrors BackupManagerImpl.connectLocked's real
// mint-vs-validate behavior closely enough for this ViewModel's branching.
private class FakeBackupManager : BackupManager {
    override val backupState = MutableStateFlow<BackupState>(BackupState.NotConfigured)
    override val syncStatus = MutableStateFlow<SyncStatus>(SyncStatus.Disabled)
    override val issues: Flow<List<SyncIssue>> = flowOf(emptyList())
    override val notBackedUpCount: Flow<Int> = flowOf(0)

    var generatedCode = "AAAA-BBBB-CCCC-DDDD"
    var savedKey: String? = null
    var aliasesOnAccount: List<String> = emptyList()
    val mintedVaults = mutableMapOf<String, String>()
    val linkAccountCalls = mutableListOf<String>()
    var syncNowCalls = 0

    override suspend fun refreshState() {}
    override fun generateBackupCode(): String = generatedCode

    override suspend fun saveBackupKey(code: CharArray): Result<Unit> {
        savedKey = String(code)
        return Result.success(Unit)
    }

    override suspend fun linkAccount(host: BackupAuthHost, alias: String): Result<String> {
        linkAccountCalls.add(alias)
        val existingCode = mintedVaults[alias]
        return when {
            existingCode == null -> {
                mintedVaults[alias] = savedKey.orEmpty()
                Result.success("test@example.com")
            }

            existingCode == savedKey -> Result.success("test@example.com")
            else -> Result.failure(WrongBackupPasswordException())
        }
    }

    override suspend fun generateKeyAndLinkAccount(
        host: BackupAuthHost, code: CharArray, alias: String
    ): Result<String> = error("not used by OnboardingViewModel")

    override suspend fun listVaultAliases(host: BackupAuthHost): Result<List<String>> =
        Result.success(aliasesOnAccount)

    override suspend fun unlockWithCode(host: BackupAuthHost, code: CharArray): Result<Unit> = Result.success(Unit)
    override fun lockBackupKey() {}
    override suspend fun revealStoredCode(): Result<CharArray> = Result.success(CharArray(0))

    override suspend fun changeBackupKey(
        host: BackupAuthHost, oldCode: CharArray, newCode: CharArray
    ): Result<Unit> = Result.success(Unit)

    override suspend fun disableBackup(): Result<Unit> = Result.success(Unit)

    override suspend fun syncNow(host: BackupAuthHost, cipherManager: CipherManager, trigger: SyncTrigger): SyncReport {
        syncNowCalls++
        return SyncReport(0, 0, 0, 0, 0, 0L)
    }

    override suspend fun resolveIssue(
        secretId: String, resolution: ConflictResolution, host: BackupAuthHost, cipherManager: CipherManager
    ): Result<Unit> = Result.success(Unit)

    override suspend fun previewConflict(secretId: String, cipherManager: CipherManager): Result<ConflictPreview> =
        error("not used by OnboardingViewModel")

    override suspend fun retryAllFailed(host: BackupAuthHost, cipherManager: CipherManager): SyncReport =
        SyncReport(0, 0, 0, 0, 0, 0L)
}

private class FakeAnalytics : Analytics {
    val loggedEvents = mutableListOf<AnalyticsEvent>()
    override fun logEvent(event: AnalyticsEvent, builder: ParamBuilder.() -> Unit) {
        loggedEvents.add(event)
    }
}

private val fakeHost = object : BackupAuthHost {
    override val context: Context get() = throw UnsupportedOperationException("not used")
    override suspend fun launchResolution(pendingIntent: PendingIntent): Intent? = null
}

private val fakeCipherManager = object : CipherManager {
    override suspend fun encryptData(data: ByteArray): EncryptedData = EncryptedData(data, ByteArray(0))
    override suspend fun decryptData(body: ByteArray, iv: ByteArray): Result<ByteArray> = Result.success(body)
    override suspend fun canAuthenticate(): CanAuthenticate = CanAuthenticate.YES
}

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {

    private lateinit var backupManager: FakeBackupManager
    private lateinit var appLockManager: FakeAppLockManager
    private lateinit var analytics: FakeAnalytics
    private lateinit var viewModel: OnboardingViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        backupManager = FakeBackupManager()
        appLockManager = FakeAppLockManager()
        analytics = FakeAnalytics()
        viewModel = OnboardingViewModel(backupManager, appLockManager, analytics)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun selectBiometric_configuresLockAndRevealsBackupKey() = runTest {
        viewModel.onAction(OnboardingAction.SelectBiometric)

        assertTrue(appLockManager.configured)
        assertEquals(OnboardingStep.BackupKeyReveal(backupManager.generatedCode), viewModel.state.value.step)
    }

    @Test
    fun submitPin_mismatchedConfirmation_showsErrorAndStaysOnPinEntry() = runTest {
        viewModel.onAction(OnboardingAction.SelectPin)
        viewModel.onAction(OnboardingAction.UpdatePin("1234"))
        viewModel.onAction(OnboardingAction.UpdatePinConfirm("4321"))
        viewModel.onAction(OnboardingAction.SubmitPin)

        assertEquals(OnboardingFailureReason.PIN_MISMATCH, viewModel.state.value.failureReason)
        assertEquals(OnboardingStep.PinEntry, viewModel.state.value.step)
        assertTrue(!appLockManager.configured)
    }

    @Test
    fun submitPin_matchingPin_configuresLockAndRevealsBackupKey() = runTest {
        viewModel.onAction(OnboardingAction.SelectPin)
        viewModel.onAction(OnboardingAction.UpdatePin("1234"))
        viewModel.onAction(OnboardingAction.UpdatePinConfirm("1234"))
        viewModel.onAction(OnboardingAction.SubmitPin)

        assertTrue(appLockManager.configured)
        assertEquals(OnboardingStep.BackupKeyReveal(backupManager.generatedCode), viewModel.state.value.step)
    }

    // A device that already had a backup linked before onboarding existed
    // (or any other reason the two independent states got out of sync) must
    // skip straight to Done once the lock is set, instead of generating a
    // new key and failing on BackupManagerImpl's "account already linked".
    @Test
    fun selectBiometric_accountAlreadyLinked_skipsBackupKeyStepEntirely() = runTest {
        backupManager.backupState.value = BackupState.Ready("test@example.com", 0L)

        viewModel.onAction(OnboardingAction.SelectBiometric)

        assertTrue(appLockManager.configured)
        assertEquals(OnboardingStep.Done, viewModel.state.value.step)
    }

    // A stored key with no account linked yet must not be clobbered by a
    // freshly generated one either - skip straight to the Google-link step.
    @Test
    fun selectBiometric_keyAlreadySavedButNoAccountLinked_skipsToConnectGoogle() = runTest {
        backupManager.backupState.value = BackupState.NeedsAccount

        viewModel.onAction(OnboardingAction.SelectBiometric)

        assertTrue(appLockManager.configured)
        assertEquals(OnboardingStep.ConnectGoogle, viewModel.state.value.step)
    }

    @Test
    fun connectGoogle_noExistingVaults_autoCreatesDefaultAliasAndFinishes() = runTest {
        backupManager.aliasesOnAccount = emptyList()
        viewModel.onAction(OnboardingAction.SelectBiometric)
        viewModel.onAction(OnboardingAction.ConfirmBackupKeySaved)

        viewModel.onAction(OnboardingAction.ConnectGoogle(fakeHost, fakeCipherManager))

        assertEquals(listOf("default"), backupManager.linkAccountCalls)
        assertEquals(1, backupManager.syncNowCalls)
        assertEquals(OnboardingStep.Done, viewModel.state.value.step)
        assertTrue(analytics.loggedEvents.contains(AnalyticsEvent.OnboardingCompleted))
    }

    @Test
    fun connectGoogle_existingVaults_showsAliasChoice() = runTest {
        backupManager.aliasesOnAccount = listOf("default", "work")
        viewModel.onAction(OnboardingAction.SelectBiometric)
        viewModel.onAction(OnboardingAction.ConfirmBackupKeySaved)

        viewModel.onAction(OnboardingAction.ConnectGoogle(fakeHost, fakeCipherManager))

        assertEquals(OnboardingStep.AliasChoice(listOf("default", "work")), viewModel.state.value.step)
        assertTrue(backupManager.linkAccountCalls.isEmpty())
    }

    @Test
    fun restoreWithWrongKey_staysOnRestoreStepWithError() = runTest {
        backupManager.mintedVaults["work"] = "REAL-CODE"
        backupManager.aliasesOnAccount = listOf("work")
        viewModel.onAction(OnboardingAction.SelectBiometric)
        viewModel.onAction(OnboardingAction.ConfirmBackupKeySaved)
        viewModel.onAction(OnboardingAction.ConnectGoogle(fakeHost, fakeCipherManager))
        viewModel.onAction(OnboardingAction.PickAliasToRestore("work"))

        viewModel.onAction(OnboardingAction.UpdateRestoreCode("WRONG-CODE"))
        viewModel.onAction(OnboardingAction.SubmitRestoreCode(fakeHost, fakeCipherManager))

        assertEquals(OnboardingFailureReason.WRONG_KEY, viewModel.state.value.failureReason)
        assertEquals(OnboardingStep.RestoreKeyEntry("work", listOf("work")), viewModel.state.value.step)
        assertEquals(0, backupManager.syncNowCalls)
    }

    @Test
    fun restoreWithCorrectKey_finishesOnboardingAndSyncs() = runTest {
        backupManager.mintedVaults["work"] = "REAL-CODE"
        backupManager.aliasesOnAccount = listOf("work")
        viewModel.onAction(OnboardingAction.SelectBiometric)
        viewModel.onAction(OnboardingAction.ConfirmBackupKeySaved)
        viewModel.onAction(OnboardingAction.ConnectGoogle(fakeHost, fakeCipherManager))
        viewModel.onAction(OnboardingAction.PickAliasToRestore("work"))

        viewModel.onAction(OnboardingAction.UpdateRestoreCode("REAL-CODE"))
        viewModel.onAction(OnboardingAction.SubmitRestoreCode(fakeHost, fakeCipherManager))

        assertEquals(OnboardingStep.Done, viewModel.state.value.step)
        assertEquals(1, backupManager.syncNowCalls)
    }

    @Test
    fun startFresh_collidingAliasName_showsAliasTakenError() = runTest {
        backupManager.aliasesOnAccount = listOf("default")
        viewModel.onAction(OnboardingAction.SelectBiometric)
        viewModel.onAction(OnboardingAction.ConfirmBackupKeySaved)
        viewModel.onAction(OnboardingAction.ConnectGoogle(fakeHost, fakeCipherManager))
        viewModel.onAction(OnboardingAction.StartFresh)

        viewModel.onAction(OnboardingAction.UpdateNewAliasName("default"))
        viewModel.onAction(OnboardingAction.SubmitNewAlias(fakeHost, fakeCipherManager))

        assertEquals(OnboardingFailureReason.ALIAS_TAKEN, viewModel.state.value.failureReason)
        assertTrue(backupManager.linkAccountCalls.isEmpty())
    }

    @Test
    fun startFresh_newAliasName_mintsAndFinishes() = runTest {
        backupManager.aliasesOnAccount = listOf("default")
        viewModel.onAction(OnboardingAction.SelectBiometric)
        viewModel.onAction(OnboardingAction.ConfirmBackupKeySaved)
        viewModel.onAction(OnboardingAction.ConnectGoogle(fakeHost, fakeCipherManager))
        viewModel.onAction(OnboardingAction.StartFresh)

        viewModel.onAction(OnboardingAction.UpdateNewAliasName("personal"))
        viewModel.onAction(OnboardingAction.SubmitNewAlias(fakeHost, fakeCipherManager))

        assertEquals(listOf("personal"), backupManager.linkAccountCalls)
        assertEquals(OnboardingStep.Done, viewModel.state.value.step)
    }
}
