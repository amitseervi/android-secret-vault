package com.rignis.mysecrets.work

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.rignis.auth.domain.AppLockManager
import com.rignis.auth.domain.CipherManager
import com.rignis.backup.api.BackupManager
import com.rignis.backup.core.sync.BackupSyncWorker
import com.rignis.mysecrets.di.HEADLESS_CIPHER_MANAGER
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
