package com.pulse.rune.backup.api

import android.app.PendingIntent
import android.content.Context
import android.content.Intent

// Activity/Compose-side bridge for resolving a Google Drive authorization
// PendingIntent, kept out of the singleton BackupManager implementation.
// context is an Activity for the real UI-driven host, but only a Context
// (e.g. the application context) for a headless host with no Activity at
// all - Identity.getAuthorizationClient accepts either.
interface BackupAuthHost {
    val context: Context

    // Launches the given resolution PendingIntent and suspends until the
    // user responds. Returns the result Intent when granted, or null if
    // denied/cancelled - a headless host that can show no UI always
    // returns null here.
    suspend fun launchResolution(pendingIntent: PendingIntent): Intent?
}
