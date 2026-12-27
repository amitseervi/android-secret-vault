package com.pulse.rune.backup.core.sync

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Constraints
import com.pulse.rune.backup.api.BackgroundSyncScheduler
import java.util.concurrent.TimeUnit

class WorkManagerSyncScheduler(private val context: Context) : BackgroundSyncScheduler {

    override fun schedule() {
        val request = PeriodicWorkRequestBuilder<BackupSyncWorker>(1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(UNIQUE_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    override fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
    }

    companion object {
        const val UNIQUE_WORK_NAME = "backup_sync_periodic"
    }
}
