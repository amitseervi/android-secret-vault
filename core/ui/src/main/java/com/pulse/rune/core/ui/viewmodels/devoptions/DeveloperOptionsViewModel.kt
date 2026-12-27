package com.pulse.rune.core.ui.viewmodels.devoptions

import com.pulse.rune.backup.api.DevBackupSettings
import com.pulse.rune.core.base.BaseViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class DeveloperOptionsState(
    val useLocalDriveBackend: Boolean = false, val clearedLocalData: Boolean = false
)

sealed interface DeveloperOptionsEvent {
    data class OnUseLocalDriveBackendChanged(val enabled: Boolean) : DeveloperOptionsEvent
    data object OnClearLocalData : DeveloperOptionsEvent
    data object OnClearedLocalDataMessageShown : DeveloperOptionsEvent
}

// Toggling here always requires an app restart to take effect - the real
// swap happens once, at Koin module build time (BackupModule), not on every
// read of DevBackupSettings. See DevBackupSettings's own doc comment.
class DeveloperOptionsViewModel(private val devBackupSettings: DevBackupSettings) :
    BaseViewModel<DeveloperOptionsState, DeveloperOptionsEvent>() {

    private val _state = MutableStateFlow(
        DeveloperOptionsState(useLocalDriveBackend = devBackupSettings.isUsingLocalDriveBackend())
    )
    override val state: StateFlow<DeveloperOptionsState> get() = _state

    override fun onAction(e: DeveloperOptionsEvent) {
        when (e) {
            is DeveloperOptionsEvent.OnUseLocalDriveBackendChanged -> {
                devBackupSettings.setUseLocalDriveBackend(e.enabled)
                _state.update { it.copy(useLocalDriveBackend = e.enabled) }
            }

            is DeveloperOptionsEvent.OnClearLocalData -> {
                devBackupSettings.clearLocalDriveData()
                _state.update { it.copy(clearedLocalData = true) }
            }

            is DeveloperOptionsEvent.OnClearedLocalDataMessageShown -> {
                _state.update { it.copy(clearedLocalData = false) }
            }
        }
    }
}
