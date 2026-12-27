package com.pulse.rune.core.ui.viewmodels.unlock

import androidx.lifecycle.viewModelScope
import com.pulse.rune.auth.domain.AppLockManager
import com.pulse.rune.core.base.BaseViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UnlockPinState(
    val pin: String = "",
    val isBusy: Boolean = false,
    val failed: Boolean = false,
    val unlocked: Boolean = false
)

sealed interface UnlockPinAction {
    data class UpdatePin(val value: String) : UnlockPinAction
    data object Submit : UnlockPinAction
}

// Shown on app launch whenever a PIN/pattern lock is configured but this
// process's DekHolder is still empty (every fresh process, since the DEK is
// never persisted - see DekHolder). Biometric mode never reaches this
// screen; CipherManagerImpl prompts per-operation instead, with no
// equivalent "session" concept.
class UnlockPinViewModel(
    private val appLockManager: AppLockManager
) : BaseViewModel<UnlockPinState, UnlockPinAction>() {

    private val _local = MutableStateFlow(UnlockPinState())
    override val state: StateFlow<UnlockPinState> = combine(
        appLockManager.isSessionUnlocked, _local
    ) { unlocked, local -> local.copy(unlocked = unlocked) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, UnlockPinState())

    override fun onAction(e: UnlockPinAction) {
        when (e) {
            is UnlockPinAction.UpdatePin -> _local.update { it.copy(pin = e.value, failed = false) }
            UnlockPinAction.Submit -> submit()
        }
    }

    private fun submit() {
        val pin = _local.value.pin
        if (pin.isEmpty()) return
        viewModelScope.launch {
            _local.update { it.copy(isBusy = true, failed = false) }
            val result = appLockManager.unlockWithPin(pin.toCharArray())
            _local.update {
                it.copy(isBusy = false, failed = result.isFailure, pin = if (result.isSuccess) "" else it.pin)
            }
        }
    }
}
