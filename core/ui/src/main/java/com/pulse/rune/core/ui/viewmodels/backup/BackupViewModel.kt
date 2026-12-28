package com.pulse.rune.core.ui.viewmodels.backup

import androidx.lifecycle.viewModelScope
import com.pulse.rune.auth.domain.CipherManager
import com.pulse.rune.backup.api.BackupAuthHost
import com.pulse.rune.backup.api.BackupManager
import com.pulse.rune.backup.api.BackupState
import com.pulse.rune.backup.api.ConflictPreview
import com.pulse.rune.backup.api.ConflictResolution
import com.pulse.rune.backup.api.SyncIssue
import com.pulse.rune.backup.api.SyncStatus
import com.pulse.rune.backup.api.SyncTrigger
import com.pulse.rune.backup.api.VaultAlreadyExistsException
import com.pulse.rune.backup.api.WrongBackupPasswordException
import com.pulse.rune.core.base.BaseViewModel
import com.pulse.rune.mysecret.analytics.api.Analytics
import com.pulse.rune.mysecret.analytics.api.AnalyticsEvent
import com.pulse.rune.mysecret.analytics.api.AnalyticsParam
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

// Arbitrary, discarded immediately - only ever used as a throwaway
// encrypt+decrypt round trip to force the same proof-of-presence any other
// secret's CipherManager.decryptData call requires (see confirmPresence
// below). Never stored, never compared against anything.
private val PRESENCE_CHECK_MARKER = "backup_key_reveal_presence_check".toByteArray()

data class BackupPageState(
    val backupState: BackupState = BackupState.NotConfigured,
    val syncStatus: SyncStatus = SyncStatus.Disabled,
    val notBackedUpCount: Int = 0,
    val issues: List<SyncIssue> = emptyList(),
    val isBusy: Boolean = false,
    val enteredCode: String = "",
    val pendingGeneratedCode: String? = null,
    val revealedCode: String? = null,
    val lastActionFailed: Boolean = false,
    val failureReason: BackupFailureReason? = null,
    val conflictPreview: ConflictPreviewUi? = null,
    // Set only when generateKeyAndLinkAccount fails with VAULT_ALREADY_EXISTS -
    // the code the user already saved, kept around so DeleteOldBackupAndRetry
    // can reuse it without making the user generate (and re-save) a new key.
    val pendingReplaceCode: String? = null,
    // False until BackupManager has restored its persisted state - without
    // it the default NotConfigured would flash an "unlinked" warning on
    // every launch for users who do have a backup account linked.
    val isStateLoaded: Boolean = false,
    // The trigger of the sync pass currently running through this ViewModel,
    // or null. Lets the UI tell a user's pull-to-refresh (circular pull
    // indicator) from the automatic on-open sync (horizontal bar).
    val activeSyncTrigger: SyncTrigger? = null
) {
    val isPullRefreshing: Boolean
        get() = activeSyncTrigger == SyncTrigger.USER_REQUESTED

    val isAutoSyncing: Boolean
        get() = activeSyncTrigger == SyncTrigger.APP_OPEN

    // Pull-to-refresh only makes sense once a Google account is linked.
    val canSync: Boolean
        get() = isStateLoaded && !showNoBackupWarning

    // True when no Google account is linked, i.e. secrets exist only on this
    // device and would be lost with it.
    val showNoBackupWarning: Boolean
        get() = isStateLoaded &&
            (backupState == BackupState.NotConfigured || backupState == BackupState.NeedsAccount)
}

enum class BackupFailureReason { WRONG_KEY, VAULT_ALREADY_EXISTS }

// Decoded to String immediately on decrypt - the UI never holds raw
// plaintext bytes any longer than it has to.
data class ConflictPreviewUi(val secretId: String, val localTitle: String, val localBody: String, val remoteTitle: String, val remoteBody: String)

sealed interface BackupPageAction {
    data class LinkAccount(val host: BackupAuthHost) : BackupPageAction
    data object GenerateNewCode : BackupPageAction
    data object DismissGeneratedCode : BackupPageAction
    data class UpdateEnteredCode(val value: String) : BackupPageAction

    // Before any account is linked this only stores the key on the device;
    // afterwards (key re-entry) it re-validates against the linked account.
    data class SubmitCode(val host: BackupAuthHost, val code: String) : BackupPageAction

    // "Generate a new key and connect": links the account with the generated
    // key, which only succeeds when the account has no backup vault yet.
    data class ConfirmGeneratedCode(val host: BackupAuthHost) : BackupPageAction

    // Shown after ConfirmGeneratedCode fails because the account already has
    // a backup, once the user explicitly confirms they don't have that
    // backup's key: permanently deletes it, then retries with the same
    // (already-saved) code, so a forgotten key never dead-ends the flow.
    data class DeleteOldBackupAndRetry(val host: BackupAuthHost) : BackupPageAction

    data class RevealStoredCode(val cipherManager: CipherManager) : BackupPageAction
    data object DismissRevealedCode : BackupPageAction
    data class SyncNow(
        val host: BackupAuthHost, val cipherManager: CipherManager, val trigger: SyncTrigger
    ) : BackupPageAction

    data object LockKey : BackupPageAction
    data object DisableBackup : BackupPageAction
    data class ResolveIssue(
        val secretId: String,
        val resolution: ConflictResolution,
        val host: BackupAuthHost,
        val cipherManager: CipherManager
    ) : BackupPageAction

    data class RetryAllFailed(val host: BackupAuthHost, val cipherManager: CipherManager) :
        BackupPageAction

    data class PreviewConflict(val secretId: String, val cipherManager: CipherManager) : BackupPageAction
    data object DismissConflictPreview : BackupPageAction

    data object DismissError : BackupPageAction
}

class BackupViewModel(
    private val backupManager: BackupManager, private val analytics: Analytics
) : BaseViewModel<BackupPageState, BackupPageAction>() {

    private val _local = MutableStateFlow(BackupPageState())

    override val state: StateFlow<BackupPageState> = combine(
        backupManager.backupState,
        backupManager.syncStatus,
        backupManager.notBackedUpCount,
        backupManager.issues,
        _local
    ) { backupState, syncStatus, notBackedUpCount, issues, local ->
        local.copy(
            backupState = backupState,
            syncStatus = syncStatus,
            notBackedUpCount = notBackedUpCount,
            issues = issues,
            isBusy = local.isBusy || syncStatus == SyncStatus.InProgress
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, BackupPageState())

    init {
        viewModelScope.launch {
            backupManager.refreshState()
            _local.update { it.copy(isStateLoaded = true) }
        }
    }

    override fun onAction(e: BackupPageAction) {
        when (e) {
            is BackupPageAction.LinkAccount -> linkAccount(e.host)
            BackupPageAction.GenerateNewCode -> _local.update {
                it.copy(
                    pendingGeneratedCode = backupManager.generateBackupCode(),
                    pendingReplaceCode = null
                )
            }

            BackupPageAction.DismissGeneratedCode -> _local.update {
                it.copy(pendingGeneratedCode = null)
            }

            is BackupPageAction.UpdateEnteredCode -> _local.update { it.copy(enteredCode = e.value) }
            is BackupPageAction.SubmitCode -> submitCode(e.host, e.code)
            is BackupPageAction.ConfirmGeneratedCode -> confirmGeneratedCode(e.host)
            is BackupPageAction.DeleteOldBackupAndRetry -> deleteOldBackupAndRetry(e.host)
            is BackupPageAction.RevealStoredCode -> revealStoredCode(e.cipherManager)
            BackupPageAction.DismissRevealedCode -> _local.update { it.copy(revealedCode = null) }
            is BackupPageAction.SyncNow -> syncNow(e.host, e.cipherManager, e.trigger)
            BackupPageAction.LockKey -> backupManager.lockBackupKey()
            BackupPageAction.DisableBackup -> disableBackup()
            is BackupPageAction.ResolveIssue -> resolveIssue(
                e.secretId,
                e.resolution,
                e.host,
                e.cipherManager
            )

            is BackupPageAction.RetryAllFailed -> retryAllFailed(e.host, e.cipherManager)
            is BackupPageAction.PreviewConflict -> previewConflict(e.secretId, e.cipherManager)
            BackupPageAction.DismissConflictPreview -> _local.update { it.copy(conflictPreview = null) }
            BackupPageAction.DismissError -> _local.update { it.copy(lastActionFailed = false) }
        }
    }

    private inline fun withBusy(crossinline block: suspend () -> Boolean) {
        viewModelScope.launch {
            _local.update { it.copy(isBusy = true, lastActionFailed = false, failureReason = null) }
            val failed = !block()
            _local.update { it.copy(isBusy = false, lastActionFailed = failed) }
        }
    }

    private fun failureReasonOf(e: Throwable?): BackupFailureReason? = when (e) {
        is WrongBackupPasswordException -> BackupFailureReason.WRONG_KEY
        is VaultAlreadyExistsException -> BackupFailureReason.VAULT_ALREADY_EXISTS
        else -> null
    }

    private fun linkAccount(host: BackupAuthHost) = withBusy {
        val result = backupManager.linkAccount(host)
        result.onSuccess {
            Timber.d("BackupViewModel: linkAccount succeeded")
            analytics.logEvent(AnalyticsEvent.BackupAccountLinked) {}
        }.onFailure { e ->
            Timber.e(e, "BackupViewModel: linkAccount failed")
            _local.update { it.copy(failureReason = failureReasonOf(e)) }
        }
        result.isSuccess
    }

    private fun submitCode(host: BackupAuthHost, code: String) =
        withBusy {
            // Never log the code itself - only its length, to help spot
            // e.g. a stray whitespace/paste issue without logging the secret.
            val normalized = code.trim().toCharArray()
            Timber.d("BackupViewModel: submitCode called, length=%d", normalized.size)
            val result = if (state.value.backupState == BackupState.NotConfigured) {
                backupManager.saveBackupKey(normalized)
            } else {
                backupManager.unlockWithCode(host, normalized)
            }
            if (result.isSuccess) {
                Timber.d("BackupViewModel: submitCode succeeded")
                _local.update { it.copy(enteredCode = "", pendingGeneratedCode = null) }
            } else {
                Timber.e(result.exceptionOrNull(), "BackupViewModel: submitCode failed")
                _local.update { it.copy(failureReason = failureReasonOf(result.exceptionOrNull())) }
            }
            result.isSuccess
        }

    private fun confirmGeneratedCode(host: BackupAuthHost) = withBusy {
        val code = _local.value.pendingGeneratedCode
        if (code == null) {
            Timber.w("BackupViewModel: confirmGeneratedCode called with no pending code")
            return@withBusy false
        }
        val result = backupManager.generateKeyAndLinkAccount(host, code.toCharArray())
        val reason = failureReasonOf(result.exceptionOrNull())
        if (result.isSuccess) {
            Timber.d("BackupViewModel: generated key accepted (fresh vault)")
            analytics.logEvent(AnalyticsEvent.BackupEnabled) {}
        } else {
            Timber.e(result.exceptionOrNull(), "BackupViewModel: generateKeyAndLinkAccount failed")
        }
        // The key dialog closes either way: on failure the key was discarded
        // and the user starts over - except on VAULT_ALREADY_EXISTS, where the
        // already-saved code is kept so DeleteOldBackupAndRetry can reuse it.
        _local.update {
            it.copy(
                pendingGeneratedCode = null,
                failureReason = reason,
                pendingReplaceCode = if (reason == BackupFailureReason.VAULT_ALREADY_EXISTS) code else null
            )
        }
        result.isSuccess
    }

    private fun deleteOldBackupAndRetry(host: BackupAuthHost) = withBusy {
        val code = _local.value.pendingReplaceCode
        if (code == null) {
            Timber.w("BackupViewModel: deleteOldBackupAndRetry called with no pending code")
            return@withBusy false
        }
        val result = backupManager.deleteVaultAndLinkAccount(host, code.toCharArray())
        val reason = failureReasonOf(result.exceptionOrNull())
        if (result.isSuccess) {
            Timber.d("BackupViewModel: deleteOldBackupAndRetry succeeded")
            analytics.logEvent(AnalyticsEvent.BackupEnabled) {}
            _local.update { it.copy(pendingReplaceCode = null) }
        } else {
            Timber.e(result.exceptionOrNull(), "BackupViewModel: deleteOldBackupAndRetry failed")
            _local.update {
                it.copy(
                    failureReason = reason,
                    pendingReplaceCode = if (reason == BackupFailureReason.VAULT_ALREADY_EXISTS) code else null
                )
            }
        }
        result.isSuccess
    }

    // The backup code is Keystore-wrapped under a deliberately non-biometric
    // key (see KeystoreBackupCodeCipher) so a background WorkManager sync
    // job can read it unattended - but that means revealing it in the UI
    // needs its own, separate proof-of-presence gate, or anyone holding an
    // unlocked phone could read it straight out of Settings. Reuses the
    // same per-secret CipherManager every other secret in the vault is
    // gated behind, via a throwaway encrypt+decrypt round trip: a fresh
    // BiometricPrompt in biometric mode, or the already-unlocked session DEK
    // in PIN mode - identical to how any other secret is unlocked.
    private suspend fun confirmPresence(cipherManager: CipherManager): Boolean {
        val marker = cipherManager.encryptData(PRESENCE_CHECK_MARKER)
        return cipherManager.decryptData(marker.encryptedBody, marker.iv).isSuccess
    }

    private fun revealStoredCode(cipherManager: CipherManager) = withBusy {
        if (!confirmPresence(cipherManager)) {
            Timber.w("BackupViewModel: revealStoredCode cancelled - presence not confirmed")
            return@withBusy true // user declined/cancelled the prompt - not an error, nothing to show
        }
        val result = backupManager.revealStoredCode()
        result.onSuccess { code ->
            Timber.d("BackupViewModel: revealStoredCode succeeded")
            _local.update { it.copy(revealedCode = String(code)) }
        }.onFailure { e ->
            Timber.e(e, "BackupViewModel: revealStoredCode failed")
        }
        result.isSuccess
    }

    private fun syncNow(host: BackupAuthHost, cipherManager: CipherManager, trigger: SyncTrigger) =
        withBusy {
            Timber.d("BackupViewModel: syncNow started, trigger=%s", trigger.name)
            _local.update { it.copy(activeSyncTrigger = trigger) }
            val report = try {
                backupManager.syncNow(host, cipherManager, trigger)
            } finally {
                _local.update { it.copy(activeSyncTrigger = null) }
            }
            val outcome = when {
                report.failed > 0 || report.skippedNotStaged > 0 || report.conflicts > 0 -> "partial"
                else -> "success"
            }
            Timber.d(
                "BackupViewModel: syncNow finished, trigger=%s pushed=%d pulled=%d conflicts=%d failed=%d skippedNotStaged=%d",
                trigger.name, report.pushed, report.pulled, report.conflicts, report.failed, report.skippedNotStaged
            )
            analytics.logEvent(AnalyticsEvent.BackupSyncCompleted) {
                param(AnalyticsParam.SyncTriggerValue, trigger.name)
                param(AnalyticsParam.SyncResultValue, outcome)
            }
            true
        }

    private fun disableBackup() = withBusy {
        val result = backupManager.disableBackup()
        result.onSuccess {
            Timber.d("BackupViewModel: disableBackup succeeded")
            analytics.logEvent(AnalyticsEvent.BackupDisabled) {}
        }.onFailure { e ->
            Timber.e(e, "BackupViewModel: disableBackup failed")
        }
        result.isSuccess
    }

    private fun resolveIssue(
        secretId: String,
        resolution: ConflictResolution,
        host: BackupAuthHost,
        cipherManager: CipherManager
    ) = withBusy {
        val result = backupManager.resolveIssue(secretId, resolution, host, cipherManager)
        if (result.isSuccess) {
            Timber.d("BackupViewModel: resolveIssue succeeded, resolution=%s", resolution.name)
            analytics.logEvent(AnalyticsEvent.BackupConflictResolved) {
                param(AnalyticsParam.ConflictResolutionValue, resolution.name)
            }
            _local.update { if (it.conflictPreview?.secretId == secretId) it.copy(conflictPreview = null) else it }
        } else {
            Timber.e(result.exceptionOrNull(), "BackupViewModel: resolveIssue failed, resolution=%s", resolution.name)
        }
        result.isSuccess
    }

    private fun previewConflict(secretId: String, cipherManager: CipherManager) = withBusy {
        val result = backupManager.previewConflict(secretId, cipherManager)
        result.onSuccess { preview: ConflictPreview ->
            Timber.d("BackupViewModel: previewConflict succeeded, secretId=%s", secretId)
            _local.update {
                it.copy(
                    conflictPreview = ConflictPreviewUi(
                        secretId, preview.localTitle, String(preview.localBody), preview.remoteTitle,
                        String(preview.remoteBody)
                    )
                )
            }
        }.onFailure { e ->
            Timber.e(e, "BackupViewModel: previewConflict failed, secretId=%s", secretId)
        }
        result.isSuccess
    }

    private fun retryAllFailed(host: BackupAuthHost, cipherManager: CipherManager) = withBusy {
        val report = backupManager.retryAllFailed(host, cipherManager)
        Timber.d(
            "BackupViewModel: retryAllFailed finished, pushed=%d pulled=%d conflicts=%d failed=%d skippedNotStaged=%d",
            report.pushed, report.pulled, report.conflicts, report.failed, report.skippedNotStaged
        )
        report.failed == 0
    }
}
