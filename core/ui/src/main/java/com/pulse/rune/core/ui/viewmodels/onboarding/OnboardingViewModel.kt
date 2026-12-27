package com.pulse.rune.core.ui.viewmodels.onboarding

import androidx.lifecycle.viewModelScope
import com.pulse.rune.auth.domain.AppLockManager
import com.pulse.rune.auth.domain.CipherManager
import com.pulse.rune.backup.api.BackupAuthHost
import com.pulse.rune.backup.api.BackupManager
import com.pulse.rune.backup.api.BackupState
import com.pulse.rune.backup.api.DEFAULT_VAULT_ALIAS
import com.pulse.rune.backup.api.SyncTrigger
import com.pulse.rune.backup.api.VaultAlreadyExistsException
import com.pulse.rune.backup.api.WrongBackupPasswordException
import com.pulse.rune.core.base.BaseViewModel
import com.pulse.rune.mysecret.analytics.api.Analytics
import com.pulse.rune.mysecret.analytics.api.AnalyticsEvent
import com.pulse.rune.mysecret.analytics.api.AnalyticsParam
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

sealed interface OnboardingStep {
    data object ChooseLock : OnboardingStep
    data object PinEntry : OnboardingStep

    // Shown right after lock setup, before any backup key ever exists -
    // picking which Google account to use for backup comes first, so the
    // key is only ever generated once we know whether that account already
    // has one.
    data object ConnectGoogle : OnboardingStep

    // The connected account already has a backup (alias is internal
    // bookkeeping only - never shown to the user, who only ever sees "a
    // backup already exists").
    data class RestoreKeyEntry(val alias: String) : OnboardingStep

    // [replacing] = true means this key is about to replace (delete) an
    // existing backup the user confirmed they don't have the key for, as
    // opposed to minting a brand new one on an account with no backup yet.
    data class BackupKeyReveal(val code: String, val alias: String, val replacing: Boolean) : OnboardingStep
    data object Done : OnboardingStep
}

enum class OnboardingFailureReason { PIN_MISMATCH, PIN_INVALID_LENGTH, WRONG_KEY, VAULT_ALREADY_EXISTS, GENERIC }

data class OnboardingState(
    val step: OnboardingStep = OnboardingStep.ChooseLock,
    val isBusy: Boolean = false,
    val failureReason: OnboardingFailureReason? = null,
    val pin: String = "",
    val pinConfirm: String = "",
    val enteredCode: String = ""
)

sealed interface OnboardingAction {
    data object SelectBiometric : OnboardingAction
    data object SelectPin : OnboardingAction
    data class UpdatePin(val value: String) : OnboardingAction
    data class UpdatePinConfirm(val value: String) : OnboardingAction
    data object SubmitPin : OnboardingAction
    data class ConnectGoogle(val host: BackupAuthHost, val cipherManager: CipherManager) : OnboardingAction
    data class UpdateRestoreCode(val value: String) : OnboardingAction
    data class SubmitRestoreCode(val host: BackupAuthHost, val cipherManager: CipherManager) : OnboardingAction

    // Only reachable after the user explicitly confirms, from a confirm
    // dialog, that they don't have the key for the backup found at
    // ConnectGoogle - generates a fresh key and shows it (BackupKeyReveal
    // with replacing = true) before anything on Drive is actually touched.
    data object StartReplacingBackup : OnboardingAction

    data class ConfirmBackupKeySaved(val host: BackupAuthHost, val cipherManager: CipherManager) : OnboardingAction

    // The user chose not to link a backup account for now; backup can still
    // be set up later from Settings.
    data object SkipBackup : OnboardingAction

    data object DismissError : OnboardingAction
}

class OnboardingViewModel(
    private val backupManager: BackupManager,
    private val appLockManager: AppLockManager,
    private val analytics: Analytics
) : BaseViewModel<OnboardingState, OnboardingAction>() {

    private val _state = MutableStateFlow(OnboardingState())
    override val state: StateFlow<OnboardingState> = _state

    override fun onAction(e: OnboardingAction) {
        when (e) {
            OnboardingAction.SelectBiometric -> selectBiometric()
            OnboardingAction.SelectPin -> _state.update { it.copy(step = OnboardingStep.PinEntry) }
            is OnboardingAction.UpdatePin -> _state.update { it.copy(pin = e.value) }
            is OnboardingAction.UpdatePinConfirm -> _state.update { it.copy(pinConfirm = e.value) }
            OnboardingAction.SubmitPin -> submitPin()
            is OnboardingAction.ConnectGoogle -> connectGoogle(e.host, e.cipherManager)
            is OnboardingAction.UpdateRestoreCode -> _state.update { it.copy(enteredCode = e.value) }
            is OnboardingAction.SubmitRestoreCode -> submitRestoreCode(e.host, e.cipherManager)
            OnboardingAction.StartReplacingBackup -> startReplacingBackup()
            is OnboardingAction.ConfirmBackupKeySaved -> confirmBackupKeySaved(e.host, e.cipherManager)
            OnboardingAction.SkipBackup -> viewModelScope.launch {
                logOnboardingCompleted()
                _state.update { it.copy(step = OnboardingStep.Done, failureReason = null) }
            }

            OnboardingAction.DismissError -> _state.update { it.copy(failureReason = null) }
        }
    }

    private inline fun withBusy(crossinline block: suspend () -> OnboardingFailureReason?) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, failureReason = null) }
            val failure = block()
            _state.update { it.copy(isBusy = false, failureReason = failure) }
        }
    }

    private fun selectBiometric() = withBusy {
        val result = appLockManager.setupBiometricLock()
        if (result.isSuccess) proceedAfterLockConfigured()
        result.onFailure { Timber.e(it, "OnboardingViewModel: setupBiometricLock failed") }
        if (result.isSuccess) null else OnboardingFailureReason.GENERIC
    }

    private fun submitPin() = withBusy {
        val pin = _state.value.pin
        val confirm = _state.value.pinConfirm
        if (pin.length !in 4..6) return@withBusy OnboardingFailureReason.PIN_INVALID_LENGTH
        if (pin != confirm) return@withBusy OnboardingFailureReason.PIN_MISMATCH

        val result = appLockManager.setupPinLock(pin.toCharArray())
        if (result.isSuccess) proceedAfterLockConfigured()
        result.onFailure { Timber.e(it, "OnboardingViewModel: setupPinLock failed") }
        if (result.isSuccess) null else OnboardingFailureReason.GENERIC
    }

    // Lock setup (AppLockManager) and backup linking (BackupManager) are two
    // independent, separately-persisted pieces of state - a device that
    // already had a backup key saved before this onboarding flow existed
    // (or any other reason the two got out of sync) carries that into
    // ConnectGoogle too (see connectGoogle's NeedsAccount branch) rather
    // than silently generating a second key. An account already fully
    // linked skips straight to Done.
    private suspend fun proceedAfterLockConfigured() {
        backupManager.refreshState()
        when (backupManager.backupState.value) {
            is BackupState.NotConfigured, is BackupState.NeedsAccount ->
                _state.update { it.copy(step = OnboardingStep.ConnectGoogle, pin = "", pinConfirm = "") }

            else -> {
                logOnboardingCompleted()
                _state.update { it.copy(step = OnboardingStep.Done, pin = "", pinConfirm = "") }
            }
        }
    }

    // Read back from AppLockManager rather than threading the choice through
    // OnboardingState - this is always the source of truth, and stays
    // correct even if a step is skipped (see proceedAfterLockConfigured).
    private suspend fun logOnboardingCompleted() {
        val method = appLockManager.currentLockMethod()
        analytics.logEvent(AnalyticsEvent.OnboardingCompleted) {
            param(AnalyticsParam.LockMethodValue, method?.name ?: "unknown")
        }
    }

    // Signs in and checks whether the chosen account already has a backup
    // before any key is ever generated - a key is only shown once we know
    // it won't be thrown away a moment later because a backup already
    // exists under it.
    private fun connectGoogle(host: BackupAuthHost, cipherManager: CipherManager) = withBusy {
        val aliases = backupManager.listVaultAliases(host).getOrElse {
            Timber.e(it, "OnboardingViewModel: listVaultAliases failed")
            return@withBusy OnboardingFailureReason.GENERIC
        }
        if (aliases.isNotEmpty()) {
            val alias = aliases.firstOrNull { it == DEFAULT_VAULT_ALIAS } ?: aliases.first()
            _state.update { it.copy(step = OnboardingStep.RestoreKeyEntry(alias), enteredCode = "") }
            return@withBusy null
        }
        if (backupManager.backupState.value is BackupState.NeedsAccount) {
            // A key was already saved before this onboarding run reached
            // here (pre-existing device state) - mint with it instead of
            // generating and showing a second key nobody asked to save.
            finishLinking(host, DEFAULT_VAULT_ALIAS, cipherManager)
        } else {
            val code = backupManager.generateBackupCode()
            _state.update { it.copy(step = OnboardingStep.BackupKeyReveal(code, DEFAULT_VAULT_ALIAS, replacing = false)) }
            null
        }
    }

    private fun submitRestoreCode(host: BackupAuthHost, cipherManager: CipherManager) = withBusy {
        val step = _state.value.step as? OnboardingStep.RestoreKeyEntry
            ?: return@withBusy OnboardingFailureReason.GENERIC
        val code = _state.value.enteredCode.trim()
        if (code.isEmpty()) return@withBusy OnboardingFailureReason.GENERIC

        backupManager.saveBackupKey(code.toCharArray()).getOrElse {
            Timber.e(it, "OnboardingViewModel: saveBackupKey (restore) failed")
            return@withBusy OnboardingFailureReason.GENERIC
        }
        finishLinking(host, step.alias, cipherManager)
    }

    // Only reachable after the user explicitly confirms, from a confirm
    // dialog, that they don't have the key for the backup found at
    // connectGoogle - generates a fresh key and shows it before anything on
    // Drive is touched (see confirmBackupKeySaved, which does the actual
    // delete-and-replace once the user confirms they've saved this one).
    private fun startReplacingBackup() {
        val step = _state.value.step as? OnboardingStep.RestoreKeyEntry ?: return
        val code = backupManager.generateBackupCode()
        _state.update { it.copy(step = OnboardingStep.BackupKeyReveal(code, step.alias, replacing = true)) }
    }

    private fun confirmBackupKeySaved(host: BackupAuthHost, cipherManager: CipherManager) = withBusy {
        val step = _state.value.step as? OnboardingStep.BackupKeyReveal
            ?: return@withBusy OnboardingFailureReason.GENERIC
        val result = if (step.replacing) {
            backupManager.deleteVaultAndLinkAccount(host, step.code.toCharArray(), step.alias)
        } else {
            backupManager.generateKeyAndLinkAccount(host, step.code.toCharArray(), step.alias)
        }
        result.onFailure {
            Timber.e(
                it, "OnboardingViewModel: confirmBackupKeySaved failed, alias=%s replacing=%s", step.alias, step.replacing
            )
        }
        afterLinked(result, host, cipherManager)
    }

    // Links the given alias (minting a fresh vault if it doesn't exist yet,
    // validating against it otherwise - see BackupManagerImpl.connectLocked)
    // and pulls down any existing content before handing off to Home.
    private suspend fun finishLinking(host: BackupAuthHost, alias: String, cipherManager: CipherManager): OnboardingFailureReason? {
        val result = backupManager.linkAccount(host, alias)
        result.onFailure { e -> Timber.e(e, "OnboardingViewModel: linkAccount failed, alias=%s", alias) }
        return afterLinked(result, host, cipherManager)
    }

    private suspend fun afterLinked(
        result: Result<String>, host: BackupAuthHost, cipherManager: CipherManager
    ): OnboardingFailureReason? {
        val failure = result.exceptionOrNull()?.let {
            when (it) {
                is WrongBackupPasswordException -> OnboardingFailureReason.WRONG_KEY
                is VaultAlreadyExistsException -> OnboardingFailureReason.VAULT_ALREADY_EXISTS
                else -> OnboardingFailureReason.GENERIC
            }
        }
        if (failure != null) return failure

        backupManager.syncNow(host, cipherManager, SyncTrigger.AFTER_UNLOCK)
        logOnboardingCompleted()
        _state.update { it.copy(step = OnboardingStep.Done) }
        return null
    }
}
