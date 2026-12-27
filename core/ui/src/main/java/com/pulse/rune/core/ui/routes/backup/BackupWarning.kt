package com.pulse.rune.core.ui.routes.backup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pulse.rune.core.ui.viewmodels.backup.BackupViewModel

// True while no backup account is linked (and the persisted state has been
// loaded) - drives the warning badges in the drawer and Settings.
@Composable
fun rememberShowBackupWarning(viewModel: BackupViewModel): Boolean {
    val state by viewModel.state.collectAsStateWithLifecycle()
    return state.showNoBackupWarning
}
