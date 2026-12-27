package com.pulse.rune.core.ui.routes.unlock

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pulse.rune.core.ui.R
import com.pulse.rune.core.ui.viewmodels.unlock.UnlockPinAction
import com.pulse.rune.core.ui.viewmodels.unlock.UnlockPinViewModel

// No back navigation - this is the only way past it when a PIN/pattern lock
// is configured (see MainActivity's startDestination logic).
@Composable
fun UnlockPinRoute(viewModel: UnlockPinViewModel, onUnlocked: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val onAction: (UnlockPinAction) -> Unit = viewModel::onAction

    LaunchedEffect(state.unlocked) {
        if (state.unlocked) onUnlocked()
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(24.dp)
                .fillMaxSize(),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = stringResource(R.string.unlock_pin_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.unlock_pin_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(24.dp))
            OutlinedTextField(
                value = state.pin,
                onValueChange = { onAction(UnlockPinAction.UpdatePin(it.filter(Char::isDigit).take(6))) },
                label = { Text(stringResource(R.string.onboarding_pin_label)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { onAction(UnlockPinAction.Submit) },
                enabled = !state.isBusy && state.pin.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.unlock_pin_button)) }
            if (state.failed) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.unlock_pin_wrong),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}
