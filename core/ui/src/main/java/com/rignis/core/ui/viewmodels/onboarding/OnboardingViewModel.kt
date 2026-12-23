package com.rignis.core.ui.viewmodels.onboarding

import androidx.lifecycle.viewModelScope
import com.rignis.auth.domain.AppLockManager
import com.rignis.auth.domain.CipherManager
import com.rignis.backup.api.BackupAuthHost
import com.rignis.backup.api.BackupManager
import com.rignis.backup.api.BackupState
import com.rignis.backup.api.DEFAULT_VAULT_ALIAS
import com.rignis.backup.api.SyncTrigger
import com.rignis.backup.api.VaultAlreadyExistsException
import com.rignis.backup.api.WrongBackupPasswordException
import com.rignis.core.base.BaseViewModel
import com.rignis.mysecret.analytics.api.Analytics
import com.rignis.mysecret.analytics.api.AnalyticsEvent
import com.rignis.mysecret.analytics.api.AnalyticsParam
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

sealed interface OnboardingStep {
    data object ChooseLock : OnboardingStep
    data object PinEntry : OnboardingStep
    data class BackupKeyReveal(val code: String) : OnboardingStep
    data object ConnectGoogle : OnboardingStep
    data class AliasChoice(val aliases: List<String>) : OnboardingStep
    data class RestoreKeyEntry(val alias: String, val aliases: List<String>) : OnboardingStep
    data class NewAliasEntry(val aliases: List<String>) : OnboardingStep
    data object Done : OnboardingStep
}

enum class OnboardingFailureReason { PIN_MISMATCH, PIN_INVALID_LENGTH, WRONG_KEY, VAULT_ALREADY_EXISTS, ALIAS_TAKEN, GENERIC }

data class OnboardingState(
    val step: OnboardingStep = OnboardingStep.ChooseLock,
    val isBusy: Boolean = false,
    val failureReason: OnboardingFailureReason? = null,
    val pin: String = "",
    val pinConfirm: String = "",
    val enteredCode: String = "",
    val newAliasName: String = ""
)

sealed interface OnboardingAction {
    data object SelectBiometric : OnboardingAction
    data object SelectPin : OnboardingAction
    data class UpdatePin(val value: String) : OnboardingAction
    data class UpdatePinConfirm(val value: String) : OnboardingAction
    data object SubmitPin : OnboardingAction
    data object ConfirmBackupKeySaved : OnboardingAction
    data class ConnectGoogle(val host: BackupAuthHost, val cipherManager: CipherManager) : OnboardingAction
    data class PickAliasToRestore(val alias: String) : OnboardingAction
    data object BackToAliasChoice : OnboardingAction
    data object StartFresh : OnboardingAction
    data class UpdateNewAliasName(val value: String) : OnboardingAction
    data class SubmitNewAlias(val host: BackupAuthHost, val cipherManager: CipherManager) : OnboardingAction
    data class UpdateRestoreCode(val value: String) : OnboardingAction
    data class SubmitRestoreCode(val host: BackupAuthHost, val cipherManager: CipherManager) : OnboardingAction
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
            OnboardingAction.ConfirmBackupKeySaved -> confirmBackupKeySaved()
            is OnboardingAction.ConnectGoogle -> connectGoogle(e.host, e.cipherManager)
            is OnboardingAction.PickAliasToRestore -> pickAliasToRestore(e.alias)
            OnboardingAction.BackToAliasChoice -> backToAliasChoice()
            OnboardingAction.StartFresh -> startFresh()
            is OnboardingAction.UpdateNewAliasName -> _state.update { it.copy(newAliasName = e.value) }
            is OnboardingAction.SubmitNewAlias -> submitNewAlias(e.host, e.cipherManager)
            is OnboardingAction.UpdateRestoreCode -> _state.update { it.copy(enteredCode = e.value) }
            is OnboardingAction.SubmitRestoreCode -> submitRestoreCode(e.host, e.cipherManager)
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
    // already had a backup linked before this onboarding flow existed (or
    // any other reason the two got out of sync) must not try to generate and
    // save a brand new backup key, which would fail with "an account is
    // already linked" (BackupManagerImpl.saveBackupKey) or silently stomp an
    // already-stored real key. Only a truly fresh device goes through the
    // backup-key/Google-linking steps at all.
    private suspend fun proceedAfterLockConfigured() {
        backupManager.refreshState()
        when (backupManager.backupState.value) {
            is BackupState.NotConfigured -> revealBackupKey()
            is BackupState.NeedsAccount -> _state.update { it.copy(step = OnboardingStep.ConnectGoogle, pin = "", pinConfirm = "") }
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

    private fun revealBackupKey() {
        val code = backupManager.generateBackupCode()
        _state.update { it.copy(step = OnboardingStep.BackupKeyReveal(code), pin = "", pinConfirm = "") }
    }

    private fun confirmBackupKeySaved() = withBusy {
        val code = (_state.value.step as? OnboardingStep.BackupKeyReveal)?.code
            ?: return@withBusy OnboardingFailureReason.GENERIC
        val result = backupManager.saveBackupKey(code.toCharArray())
        result.onSuccess {
            _state.update { it.copy(step = OnboardingStep.ConnectGoogle) }
        }.onFailure { Timber.e(it, "OnboardingViewModel: saveBackupKey failed") }
        if (result.isSuccess) null else OnboardingFailureReason.GENERIC
    }

    private fun connectGoogle(host: BackupAuthHost, cipherManager: CipherManager) = withBusy {
        val aliases = backupManager.listVaultAliases(host).getOrElse {
            Timber.e(it, "OnboardingViewModel: listVaultAliases failed")
            return@withBusy OnboardingFailureReason.GENERIC
        }
        if (aliases.isEmpty()) {
            finishLinking(host, DEFAULT_VAULT_ALIAS, cipherManager)
        } else {
            _state.update { it.copy(step = OnboardingStep.AliasChoice(aliases)) }
            null
        }
    }

    private fun pickAliasToRestore(alias: String) {
        val aliases = (_state.value.step as? OnboardingStep.AliasChoice)?.aliases.orEmpty()
        _state.update { it.copy(step = OnboardingStep.RestoreKeyEntry(alias, aliases), enteredCode = "") }
    }

    private fun backToAliasChoice() {
        val aliases = when (val step = _state.value.step) {
            is OnboardingStep.RestoreKeyEntry -> step.aliases
            is OnboardingStep.NewAliasEntry -> step.aliases
            else -> emptyList()
        }
        _state.update { it.copy(step = OnboardingStep.AliasChoice(aliases)) }
    }

    private fun startFresh() {
        val aliases = (_state.value.step as? OnboardingStep.AliasChoice)?.aliases.orEmpty()
        _state.update { it.copy(step = OnboardingStep.NewAliasEntry(aliases), newAliasName = "") }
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

    private fun submitNewAlias(host: BackupAuthHost, cipherManager: CipherManager) = withBusy {
        val step = _state.value.step as? OnboardingStep.NewAliasEntry
            ?: return@withBusy OnboardingFailureReason.GENERIC
        val name = _state.value.newAliasName.trim()
        if (name.isEmpty()) return@withBusy OnboardingFailureReason.GENERIC
        if (step.aliases.contains(name)) return@withBusy OnboardingFailureReason.ALIAS_TAKEN

        finishLinking(host, name, cipherManager)
    }

    // Links the given alias (minting a fresh vault if it doesn't exist yet,
    // validating against it otherwise - see BackupManagerImpl.connectLocked)
    // and pulls down any existing content before handing off to Home.
    private suspend fun finishLinking(host: BackupAuthHost, alias: String, cipherManager: CipherManager): OnboardingFailureReason? {
        val result = backupManager.linkAccount(host, alias)
        result.onFailure { e ->
            Timber.e(e, "OnboardingViewModel: linkAccount failed, alias=%s", alias)
        }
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
