package com.pulse.rune.vault.work

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.pulse.rune.auth.domain.AppLockManager
import com.pulse.rune.auth.domain.CipherManager
import com.pulse.rune.backup.api.BackupManager
import com.pulse.rune.backup.core.sync.BackupSyncWorker
import com.pulse.rune.vault.di.HEADLESS_CIPHER_MANAGER
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

// Resolves a Worker's dependencies from Koin instead of WorkManager's
// default no-arg reflection, so BackupSyncWorker can take the same
// constructor-injected dependencies as everything else in this app.
class KoinWorkerFactory : WorkerFactory(), KoinComponent {
    private val backupManager: BackupManager by inject()
    private val cipherManager: CipherManager by inject(HEADLESS_CIPHER_MANAGER)
    private val appLockManager: AppLockManager by inject()

    override fun createWorker(
        appContext: Context, workerClassName: String, workerParameters: WorkerParameters
    ): ListenableWorker? = when (workerClassName) {
        BackupSyncWorker::class.java.name -> BackupSyncWorker(
            appContext, workerParameters, backupManager, cipherManager, appLockManager
        )

        else -> null
    }
}
