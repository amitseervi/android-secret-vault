package com.pulse.rune.backup.api

// Starts/stops the periodic background sync job (WorkManager, implemented
// in backup:core) - kept as an interface here so BackupManagerImpl can
// depend on it without backup:api pulling in androidx.work.
interface BackgroundSyncScheduler {
    // Enqueues the periodic job if it isn't already scheduled (idempotent -
    // safe to call on every successful link/restore).
    fun schedule()

    fun cancel()
}
