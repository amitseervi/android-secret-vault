package com.pulse.rune.backup.core.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.pulse.rune.auth.domain.AppLockManager
import com.pulse.rune.auth.domain.CipherManager
import com.pulse.rune.auth.domain.LockMethod
import com.pulse.rune.backup.api.BackupManager
import com.pulse.rune.backup.api.SyncTrigger
import timber.log.Timber

// Runs the exact same BackupManager.syncNow path a foreground "Back up now"
// tap would, on a periodic schedule, via a headless auth host and a
// Keystore-only (no biometric) cipher manager - see HeadlessBackupAuthHost/
// HeadlessCipherManager in auth:data for why that's safe (encrypt-only,
// never decrypt).
class BackupSyncWorker(
    appContext: Context,
    params: WorkerParameters,
    private val backupManager: BackupManager,
    private val cipherManager: CipherManager,
    private val appLockManager: AppLockManager
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        // PIN/pattern mode's encryption key (the DEK) only ever exists in
        // memory during an unlocked foreground session - a headless Worker
        // never has one, so running sync here would push content re-wrapped
        // under a key the foreground app could never get back. Biometric
        // mode's Keystore key has no such restriction. PIN/pattern users
        // still get synced via the existing app-open/user-triggered paths.
        if (appLockManager.currentLockMethod() != LockMethod.BIOMETRIC) {
            Timber.d("BackupSyncWorker: skipped, active lock method does not support headless sync")
            return Result.success()
        }

        val host = HeadlessBackupAuthHost(applicationContext)
        val report = backupManager.syncNow(host, cipherManager, SyncTrigger.SCHEDULED)
        Timber.d(
            "BackupSyncWorker: finished pushed=%d pulled=%d conflicts=%d failed=%d skippedNotStaged=%d",
            report.pushed, report.pulled, report.conflicts, report.failed, report.skippedNotStaged
        )
        return if (report.failed > 0) Result.retry() else Result.success()
    }
}
