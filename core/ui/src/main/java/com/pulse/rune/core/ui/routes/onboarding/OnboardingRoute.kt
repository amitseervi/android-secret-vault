package com.pulse.rune.core.ui.routes.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pulse.rune.auth.domain.CanAuthenticate
import com.pulse.rune.auth.domain.CipherManager
import com.pulse.rune.backup.api.BackupAuthHost
import com.pulse.rune.core.ui.R
import com.pulse.rune.core.ui.analytics.TrackScreen
import com.pulse.rune.core.ui.routes.backup.BackupKeyDisplay
import com.pulse.rune.core.ui.routes.backup.BusyIndicator
import com.pulse.rune.core.ui.routes.backup.HowBackupWorksCard
import com.pulse.rune.core.ui.routes.backup.SegmentedCodeInput
import com.pulse.rune.core.ui.routes.backup.rememberBackupAuthHost
import com.pulse.rune.core.ui.routes.detail.ClipBoardHandler
import com.pulse.rune.core.ui.viewmodels.onboarding.OnboardingAction
import com.pulse.rune.core.ui.viewmodels.onboarding.OnboardingFailureReason
import com.pulse.rune.core.ui.viewmodels.onboarding.OnboardingState
import com.pulse.rune.core.ui.viewmodels.onboarding.OnboardingStep
import com.pulse.rune.core.ui.viewmodels.onboarding.OnboardingViewModel
import com.pulse.rune.mysecret.analytics.api.Analytics

// Mandatory, forward-only first-run flow: lock method -> Google account ->
// restore-or-create (a backup key is only ever generated once we know
// whether the connected account already has one). No back navigation
// between steps (see AppNavigation.kt's onComplete, which pops this whole
// route off the back stack once Done is reached).
@Composable
fun OnboardingRoute(
    viewModel: OnboardingViewModel,
    cipherManager: CipherManager,
    clipBoardHandler: ClipBoardHandler,
    analytics: Analytics,
    onComplete: () -> Unit
) {
    TrackScreen(analytics, "Onboarding")
    val state by viewModel.state.collectAsStateWithLifecycle()
    val host = rememberBackupAuthHost()
    val onAction: (OnboardingAction) -> Unit = viewModel::onAction

    LaunchedEffect(state.step) {
        if (state.step is OnboardingStep.Done) onComplete()
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(24.dp)
                .verticalScroll(rememberScrollState())
                .fillMaxSize(),
            verticalArrangement = Arrangement.Center
        ) {
            when (val step = state.step) {
                OnboardingStep.ChooseLock -> ChooseLockStep(cipherManager, state, onAction)
                OnboardingStep.PinEntry -> PinEntryStep(state, onAction)
                OnboardingStep.ConnectGoogle -> ConnectGoogleStep(state, onAction, host, cipherManager)
                is OnboardingStep.RestoreKeyEntry -> RestoreKeyEntryStep(state, onAction, host, cipherManager)
                is OnboardingStep.BackupKeyReveal -> BackupKeyRevealStep(
                    step.code, step.replacing, state, onAction, host, cipherManager, clipBoardHandler
                )

                OnboardingStep.Done -> Unit
            }

            if (state.isBusy) {
                val message = when (state.step) {
                    OnboardingStep.ConnectGoogle -> R.string.backup_progress_connecting
                    is OnboardingStep.RestoreKeyEntry -> R.string.backup_progress_restoring
                    is OnboardingStep.BackupKeyReveal -> R.string.backup_progress_setting_up
                    else -> null
                }
                if (message != null) {
                    Spacer(Modifier.height(16.dp))
                    BusyIndicator(stringResource(message))
                }
            }

            state.failureReason?.let { reason ->
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(failureReasonText(reason)),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}

private fun failureReasonText(reason: OnboardingFailureReason): Int = when (reason) {
    OnboardingFailureReason.PIN_MISMATCH -> R.string.onboarding_error_pin_mismatch
    OnboardingFailureReason.PIN_INVALID_LENGTH -> R.string.onboarding_error_pin_invalid_length
    OnboardingFailureReason.WRONG_KEY -> R.string.backup_key_wrong_for_account
    OnboardingFailureReason.VAULT_ALREADY_EXISTS -> R.string.vault_already_exists_message
    OnboardingFailureReason.GENERIC -> R.string.generic_action_failed
}

@Composable
private fun ChooseLockStep(cipherManager: CipherManager, state: OnboardingState, onAction: (OnboardingAction) -> Unit) {
    val canUseBiometric by produceState(initialValue = false, cipherManager) {
        value = cipherManager.canAuthenticate() == CanAuthenticate.YES
    }
    StepTitle(stringResource(R.string.onboarding_choose_lock_title), stringResource(R.string.onboarding_choose_lock_body))
    Spacer(Modifier.height(24.dp))
    if (canUseBiometric) {
        Button(
            onClick = { onAction(OnboardingAction.SelectBiometric) },
            enabled = !state.isBusy,
            modifier = Modifier.fillMaxWidth()
        ) { Text(stringResource(R.string.onboarding_use_biometric)) }
        Spacer(Modifier.height(8.dp))
    }
    OutlinedButton(
        onClick = { onAction(OnboardingAction.SelectPin) },
        enabled = !state.isBusy,
        modifier = Modifier.fillMaxWidth()
    ) { Text(stringResource(R.string.onboarding_use_pin)) }
}

@Composable
private fun PinEntryStep(state: OnboardingState, onAction: (OnboardingAction) -> Unit) {
    StepTitle(stringResource(R.string.onboarding_pin_title), stringResource(R.string.onboarding_pin_body))
    Spacer(Modifier.height(24.dp))
    OutlinedTextField(
        value = state.pin,
        onValueChange = { onAction(OnboardingAction.UpdatePin(it.filter(Char::isDigit).take(6))) },
        label = { Text(stringResource(R.string.onboarding_pin_label)) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = state.pinConfirm,
        onValueChange = { onAction(OnboardingAction.UpdatePinConfirm(it.filter(Char::isDigit).take(6))) },
        label = { Text(stringResource(R.string.onboarding_pin_confirm_label)) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = { onAction(OnboardingAction.SubmitPin) },
        enabled = !state.isBusy && state.pin.isNotEmpty() && state.pinConfirm.isNotEmpty(),
        modifier = Modifier.fillMaxWidth()
    ) { Text(stringResource(R.string.onboarding_continue)) }
}

@Composable
private fun BackupKeyRevealStep(
    code: String,
    replacing: Boolean,
    state: OnboardingState,
    onAction: (OnboardingAction) -> Unit,
    host: BackupAuthHost,
    cipherManager: CipherManager,
    clipBoardHandler: ClipBoardHandler
) {
    StepTitle(
        stringResource(if (replacing) R.string.onboarding_replace_key_title else R.string.onboarding_backup_key_title),
        stringResource(if (replacing) R.string.onboarding_replace_key_body else R.string.onboarding_backup_key_body)
    )
    Spacer(Modifier.height(24.dp))
    BackupKeyDisplay(code = code, onCopy = { clipBoardHandler.copyPassword(code) })
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = { onAction(OnboardingAction.ConfirmBackupKeySaved(host, cipherManager)) },
        enabled = !state.isBusy,
        modifier = Modifier.fillMaxWidth()
    ) { Text(stringResource(if (replacing) R.string.delete_old_backup_button else R.string.ive_saved_this_key)) }
}

@Composable
private fun ConnectGoogleStep(
    state: OnboardingState, onAction: (OnboardingAction) -> Unit, host: BackupAuthHost, cipherManager: CipherManager
) {
    StepTitle(stringResource(R.string.onboarding_connect_google_title), stringResource(R.string.onboarding_connect_google_body))
    Spacer(Modifier.height(24.dp))
    Button(
        onClick = { onAction(OnboardingAction.ConnectGoogle(host, cipherManager)) },
        enabled = !state.isBusy,
        modifier = Modifier.fillMaxWidth()
    ) { Text(stringResource(R.string.onboarding_connect_google_action)) }
    Spacer(Modifier.height(8.dp))
    TextButton(
        onClick = { onAction(OnboardingAction.SkipBackup) },
        enabled = !state.isBusy,
        modifier = Modifier.fillMaxWidth()
    ) { Text(stringResource(R.string.onboarding_skip_backup)) }
    Text(
        text = stringResource(R.string.onboarding_skip_backup_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(Modifier.height(24.dp))
    HowBackupWorksCard()
}

@Composable
private fun RestoreKeyEntryStep(
    state: OnboardingState,
    onAction: (OnboardingAction) -> Unit,
    host: BackupAuthHost,
    cipherManager: CipherManager
) {
    var showDeleteConfirm by remember { mutableStateOf(false) }

    StepTitle(
        stringResource(R.string.onboarding_restore_key_title),
        stringResource(R.string.onboarding_restore_key_body)
    )
    Spacer(Modifier.height(24.dp))
    SegmentedCodeInput(
        value = state.enteredCode,
        onValueChange = { onAction(OnboardingAction.UpdateRestoreCode(it)) }
    )
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = { onAction(OnboardingAction.SubmitRestoreCode(host, cipherManager)) },
        enabled = !state.isBusy && state.enteredCode.isNotBlank(),
        modifier = Modifier.fillMaxWidth()
    ) { Text(stringResource(R.string.onboarding_continue)) }
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = { showDeleteConfirm = true }, enabled = !state.isBusy) {
        Text(stringResource(R.string.onboarding_lost_key))
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.delete_old_backup_confirm_title)) },
            text = { Text(stringResource(R.string.delete_old_backup_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    onAction(OnboardingAction.StartReplacingBackup)
                }) {
                    Text(stringResource(R.string.delete_old_backup_button))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun StepTitle(title: String, body: String) {
    Text(text = title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    Text(text = body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
