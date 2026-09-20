package com.rignis.core.ui.viewmodels.backup

import androidx.lifecycle.viewModelScope
import com.rignis.auth.domain.CipherManager
import com.rignis.backup.api.BackupAuthHost
import com.rignis.backup.api.BackupManager
import com.rignis.backup.api.BackupState
import com.rignis.backup.api.ConflictResolution
import com.rignis.backup.api.SyncIssue
import com.rignis.backup.api.SyncStatus
import com.rignis.backup.api.SyncTrigger
import com.rignis.core.base.BaseViewModel
import com.rignis.mysecret.analytics.api.Analytics
import com.rignis.mysecret.analytics.api.AnalyticsEvent
import com.rignis.mysecret.analytics.api.AnalyticsParam
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

data class BackupPageState(
    val backupState: BackupState = BackupState.NotConfigured,
    val syncStatus: SyncStatus = SyncStatus.Disabled,
    val notBackedUpCount: Int = 0,
    val issues: List<SyncIssue> = emptyList(),
    val isBusy: Boolean = false,
    val enteredCode: String = "",
    val pendingGeneratedCode: String? = null,
    val revealedCode: String? = null,
    val vaultOverwriteWarning: Boolean = false,
    val lastActionFailed: Boolean = false
)

sealed interface BackupPageAction {
    data class LinkAccount(val host: BackupAuthHost) : BackupPageAction
    data object GenerateNewCode : BackupPageAction
    data object DismissGeneratedCode : BackupPageAction
    data class UpdateEnteredCode(val value: String) : BackupPageAction

    // Works whether this account has no vault yet (mints one) or already
    // has one (validates against it) - BackupManager figures out which.
    data class SubmitCode(
        val host: BackupAuthHost, val cipherManager: CipherManager, val code: String
    ) : BackupPageAction

    // For the "Generate a new backup key" flow specifically: checks whether
    // a vault already exists on Drive first, since a freshly random code
    // can never legitimately match one - surfaces vaultOverwriteWarning
    // instead of a confusing "wrong code" failure.
    data class ConfirmGeneratedCode(val host: BackupAuthHost, val cipherManager: CipherManager) : BackupPageAction
    data object DismissOverwriteWarning : BackupPageAction
    data class ConfirmOverwriteVault(val host: BackupAuthHost, val cipherManager: CipherManager) : BackupPageAction

    data class RevealStoredCode(val cipherManager: CipherManager) : BackupPageAction
    data object DismissRevealedCode : BackupPageAction
    data class SyncNow(
        val host: BackupAuthHost, val cipherManager: CipherManager, val trigger: SyncTrigger
    ) : BackupPageAction

    data object LockKey : BackupPageAction
    data class DisableBackup(val deleteCloudCopy: Boolean) : BackupPageAction
    data class ResolveIssue(
        val secretId: String,
        val resolution: ConflictResolution,
        val host: BackupAuthHost,
        val cipherManager: CipherManager
    ) : BackupPageAction

    data class RetryAllFailed(val host: BackupAuthHost, val cipherManager: CipherManager) :
        BackupPageAction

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
        viewModelScope.launch { backupManager.refreshState() }
    }

    override fun onAction(e: BackupPageAction) {
        when (e) {
            is BackupPageAction.LinkAccount -> linkAccount(e.host)
            BackupPageAction.GenerateNewCode -> _local.update {
                it.copy(pendingGeneratedCode = backupManager.generateBackupCode())
            }

            BackupPageAction.DismissGeneratedCode -> _local.update {
                it.copy(pendingGeneratedCode = null, vaultOverwriteWarning = false)
            }

            is BackupPageAction.UpdateEnteredCode -> _local.update { it.copy(enteredCode = e.value) }
            is BackupPageAction.SubmitCode -> submitCode(e.host, e.cipherManager, e.code)
            is BackupPageAction.ConfirmGeneratedCode -> confirmGeneratedCode(e.host, e.cipherManager)
            BackupPageAction.DismissOverwriteWarning -> _local.update { it.copy(vaultOverwriteWarning = false) }
            is BackupPageAction.ConfirmOverwriteVault -> confirmOverwriteVault(e.host, e.cipherManager)
            is BackupPageAction.RevealStoredCode -> revealStoredCode(e.cipherManager)
            BackupPageAction.DismissRevealedCode -> _local.update { it.copy(revealedCode = null) }
            is BackupPageAction.SyncNow -> syncNow(e.host, e.cipherManager, e.trigger)
            BackupPageAction.LockKey -> backupManager.lockBackupKey()
            is BackupPageAction.DisableBackup -> disableBackup(e.deleteCloudCopy)
            is BackupPageAction.ResolveIssue -> resolveIssue(
                e.secretId,
                e.resolution,
                e.host,
                e.cipherManager
            )

            is BackupPageAction.RetryAllFailed -> retryAllFailed(e.host, e.cipherManager)
            BackupPageAction.DismissError -> _local.update { it.copy(lastActionFailed = false) }
        }
    }

    private inline fun withBusy(crossinline block: suspend () -> Boolean) {
        viewModelScope.launch {
            _local.update { it.copy(isBusy = true, lastActionFailed = false) }
            val failed = !block()
            _local.update { it.copy(isBusy = false, lastActionFailed = failed) }
        }
    }

    private fun linkAccount(host: BackupAuthHost) = withBusy {
        val result = backupManager.linkAccount(host)
        result.onSuccess {
            Timber.d("BackupViewModel: linkAccount succeeded")
            analytics.logEvent(AnalyticsEvent.BackupAccountLinked) {}
        }.onFailure { e ->
            Timber.e(e, "BackupViewModel: linkAccount failed")
        }
        result.isSuccess
    }

    private fun submitCode(host: BackupAuthHost, cipherManager: CipherManager, code: String) =
        withBusy {
            // Never log the code itself - only its length, to help spot
            // e.g. a stray whitespace/paste issue without logging the secret.
            val normalized = code.trim()
            Timber.d("BackupViewModel: submitCode called, length=%d", normalized.length)
            val result = backupManager.enableBackup(host, cipherManager, normalized.toCharArray())
            if (result.isSuccess) {
                Timber.d("BackupViewModel: submitCode succeeded")
                analytics.logEvent(AnalyticsEvent.BackupEnabled) {}
                _local.update { it.copy(enteredCode = "", pendingGeneratedCode = null) }
            } else {
                Timber.e(result.exceptionOrNull(), "BackupViewModel: submitCode failed")
            }
            result.isSuccess
        }

    private fun confirmGeneratedCode(host: BackupAuthHost, cipherManager: CipherManager) = withBusy {
        val code = _local.value.pendingGeneratedCode
        if (code == null) {
            Timber.w("BackupViewModel: confirmGeneratedCode called with no pending code")
            return@withBusy false
        }
        val exists = backupManager.hasExistingVault(host).getOrElse { e ->
            Timber.e(e, "BackupViewModel: hasExistingVault failed")
            return@withBusy false
        }
        if (exists) {
            Timber.d("BackupViewModel: existing vault detected - asking to confirm overwrite")
            _local.update { it.copy(vaultOverwriteWarning = true) }
            return@withBusy true
        }
        val result = backupManager.enableBackup(host, cipherManager, code.toCharArray())
        if (result.isSuccess) {
            Timber.d("BackupViewModel: generated code accepted (fresh vault)")
            analytics.logEvent(AnalyticsEvent.BackupEnabled) {}
            _local.update { it.copy(pendingGeneratedCode = null) }
        } else {
            Timber.e(result.exceptionOrNull(), "BackupViewModel: enableBackup with generated code failed")
        }
        result.isSuccess
    }

    private fun confirmOverwriteVault(host: BackupAuthHost, cipherManager: CipherManager) = withBusy {
        val code = _local.value.pendingGeneratedCode
        if (code == null) {
            Timber.w("BackupViewModel: confirmOverwriteVault called with no pending code")
            return@withBusy false
        }
        val result = backupManager.overwriteBackupVault(host, cipherManager, code.toCharArray())
        if (result.isSuccess) {
            Timber.d("BackupViewModel: overwriteBackupVault succeeded")
            analytics.logEvent(AnalyticsEvent.BackupEnabled) {}
            _local.update { it.copy(pendingGeneratedCode = null, vaultOverwriteWarning = false) }
        } else {
            Timber.e(result.exceptionOrNull(), "BackupViewModel: overwriteBackupVault failed")
        }
        result.isSuccess
    }

    private fun revealStoredCode(cipherManager: CipherManager) = withBusy {
        val result = backupManager.revealStoredCode(cipherManager)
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
            val report = backupManager.syncNow(host, cipherManager, trigger)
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

    private fun disableBackup(deleteCloudCopy: Boolean) = withBusy {
        val result = backupManager.disableBackup(deleteCloudCopy)
        result.onSuccess {
            Timber.d("BackupViewModel: disableBackup succeeded, deleteCloudCopy=%b", deleteCloudCopy)
            analytics.logEvent(AnalyticsEvent.BackupDisabled) {}
        }.onFailure { e ->
            Timber.e(e, "BackupViewModel: disableBackup failed, deleteCloudCopy=%b", deleteCloudCopy)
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
        } else {
            Timber.e(result.exceptionOrNull(), "BackupViewModel: resolveIssue failed, resolution=%s", resolution.name)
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
