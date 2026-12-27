package com.pulse.rune.backup.core.sync

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.pulse.rune.backup.api.BackupAuthHost

// Used by the background sync Worker, which has no Activity and can show
// no UI at all. launchResolution always returns null - if Drive access was
// ever revoked, authorizeDriveAppData simply fails (no resolution to
// launch), surfacing as the existing AuthRequired/NeedsReauth issue state
// next time the user opens the app. Works for the common case because
// AuthorizationClient.authorize() returns a token directly, with no
// resolution needed, when consent was already granted.
class HeadlessBackupAuthHost(applicationContext: Context) : BackupAuthHost {
    override val context: Context = applicationContext.applicationContext

    override suspend fun launchResolution(pendingIntent: PendingIntent): Intent? = null
}
