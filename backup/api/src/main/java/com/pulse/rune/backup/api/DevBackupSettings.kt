package com.pulse.rune.backup.api

// Developer-only toggle (debug builds, never wired into release UI) that
// swaps the entire cloud-backup backend - Google sign-in and Drive storage
// both - for an offline, in-process stand-in. Read once at process start to
// decide which DriveClient/GoogleAccountAuthenticator Koin binds, so
// flipping it always takes effect on the next app restart, never mid-session.
interface DevBackupSettings {
    fun isUsingLocalDriveBackend(): Boolean
    fun setUseLocalDriveBackend(enabled: Boolean)

    // Wipes whatever the local-folder stand-in has written so far, for a
    // clean slate between test runs. No-op (and safe to call) when the real
    // Drive backend is active - there is nothing local to clear.
    fun clearLocalDriveData()
}
