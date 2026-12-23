package com.rignis.core.ui.routes.onboarding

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
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rignis.auth.domain.CanAuthenticate
import com.rignis.auth.domain.CipherManager
import com.rignis.backup.api.BackupAuthHost
import com.rignis.core.ui.R
import com.rignis.core.ui.analytics.TrackScreen
import com.rignis.core.ui.routes.backup.BackupKeyDisplay
import com.rignis.core.ui.routes.backup.rememberBackupAuthHost
import com.rignis.core.ui.routes.detail.ClipBoardHandler
import com.rignis.core.ui.viewmodels.onboarding.OnboardingAction
import com.rignis.core.ui.viewmodels.onboarding.OnboardingFailureReason
import com.rignis.core.ui.viewmodels.onboarding.OnboardingState
import com.rignis.core.ui.viewmodels.onboarding.OnboardingStep
import com.rignis.core.ui.viewmodels.onboarding.OnboardingViewModel
import com.rignis.mysecret.analytics.api.Analytics

// Mandatory, forward-only first-run flow: lock method -> backup key ->
// Google account -> restore-or-create. No back navigation between steps
// (see AppNavigation.kt's onComplete, which pops this whole route off the
// back stack once Done is reached).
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
                is OnboardingStep.BackupKeyReveal -> BackupKeyRevealStep(step.code, state, onAction, clipBoardHandler)
                OnboardingStep.ConnectGoogle -> ConnectGoogleStep(state, onAction, host, cipherManager)
                is OnboardingStep.AliasChoice -> AliasChoiceStep(step.aliases, onAction)
                is OnboardingStep.RestoreKeyEntry -> RestoreKeyEntryStep(step.alias, state, onAction, host, cipherManager)
                is OnboardingStep.NewAliasEntry -> NewAliasEntryStep(state, onAction, host, cipherManager)
                OnboardingStep.Done -> Unit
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
    OnboardingFailureReason.ALIAS_TAKEN -> R.string.onboarding_error_alias_taken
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
    code: String, state: OnboardingState, onAction: (OnboardingAction) -> Unit, clipBoardHandler: ClipBoardHandler
) {
    StepTitle(stringResource(R.string.onboarding_backup_key_title), stringResource(R.string.onboarding_backup_key_body))
    Spacer(Modifier.height(24.dp))
    BackupKeyDisplay(code = code, onCopy = { clipBoardHandler.copyPassword(code) })
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = { onAction(OnboardingAction.ConfirmBackupKeySaved) },
        enabled = !state.isBusy,
        modifier = Modifier.fillMaxWidth()
    ) { Text(stringResource(R.string.ive_saved_this_key)) }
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
}

@Composable
private fun AliasChoiceStep(aliases: List<String>, onAction: (OnboardingAction) -> Unit) {
    StepTitle(stringResource(R.string.onboarding_alias_choice_title), stringResource(R.string.onboarding_alias_choice_body))
    Spacer(Modifier.height(24.dp))
    aliases.forEach { alias ->
        OutlinedButton(
            onClick = { onAction(OnboardingAction.PickAliasToRestore(alias)) },
            modifier = Modifier.fillMaxWidth()
        ) { Text(alias) }
        Spacer(Modifier.height(8.dp))
    }
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = { onAction(OnboardingAction.StartFresh) }) {
        Text(stringResource(R.string.onboarding_start_fresh))
    }
}

@Composable
private fun RestoreKeyEntryStep(
    alias: String,
    state: OnboardingState,
    onAction: (OnboardingAction) -> Unit,
    host: BackupAuthHost,
    cipherManager: CipherManager
) {
    StepTitle(
        stringResource(R.string.onboarding_restore_key_title, alias),
        stringResource(R.string.onboarding_restore_key_body)
    )
    Spacer(Modifier.height(24.dp))
    OutlinedTextField(
        value = state.enteredCode,
        onValueChange = { onAction(OnboardingAction.UpdateRestoreCode(it)) },
        label = { Text(stringResource(R.string.backup_key_label)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = { onAction(OnboardingAction.SubmitRestoreCode(host, cipherManager)) },
        enabled = !state.isBusy && state.enteredCode.isNotBlank(),
        modifier = Modifier.fillMaxWidth()
    ) { Text(stringResource(R.string.onboarding_continue)) }
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = { onAction(OnboardingAction.BackToAliasChoice) }, enabled = !state.isBusy) {
        Text(stringResource(R.string.onboarding_choose_different_backup))
    }
}

@Composable
private fun NewAliasEntryStep(
    state: OnboardingState, onAction: (OnboardingAction) -> Unit, host: BackupAuthHost, cipherManager: CipherManager
) {
    StepTitle(stringResource(R.string.onboarding_new_alias_title), stringResource(R.string.onboarding_new_alias_body))
    Spacer(Modifier.height(24.dp))
    OutlinedTextField(
        value = state.newAliasName,
        onValueChange = { onAction(OnboardingAction.UpdateNewAliasName(it)) },
        label = { Text(stringResource(R.string.onboarding_new_alias_label)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = { onAction(OnboardingAction.SubmitNewAlias(host, cipherManager)) },
        enabled = !state.isBusy && state.newAliasName.isNotBlank(),
        modifier = Modifier.fillMaxWidth()
    ) { Text(stringResource(R.string.onboarding_create)) }
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = { onAction(OnboardingAction.BackToAliasChoice) }, enabled = !state.isBusy) {
        Text(stringResource(R.string.onboarding_back))
    }
}

@Composable
private fun StepTitle(title: String, body: String) {
    Text(text = title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    Text(text = body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
