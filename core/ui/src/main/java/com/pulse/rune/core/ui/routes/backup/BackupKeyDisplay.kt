package com.pulse.rune.core.ui.routes.backup

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pulse.rune.core.ui.R

// Shared by CloudBackupRoute's GeneratedCodeDialog and the onboarding
// backup-key step - the same "here's your key, copy it, you'll lose
// everything if you lose it" visual either way.
@Composable
fun BackupKeyDisplay(code: String, onCopy: () -> Unit) {
    Column {
        Text(
            text = code,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onCopy) {
            Icon(Icons.Outlined.ContentCopy, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.copy))
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.backup_key_warning),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
}
