package com.rignis.backup.core.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.rignis.auth.domain.AppLockManager
import com.rignis.auth.domain.CanAuthenticate
import com.rignis.auth.domain.CipherManager
import com.rignis.auth.domain.EncryptedData
import com.rignis.auth.domain.LockMethod
import com.rignis.backup.api.BackupAuthHost
import com.rignis.backup.api.BackupManager
import com.rignis.backup.api.BackupState
import com.rignis.backup.api.ConflictPreview
import com.rignis.backup.api.ConflictResolution
import com.rignis.backup.api.SyncIssue
import com.rignis.backup.api.SyncReport
import com.rignis.backup.api.SyncStatus
import com.rignis.backup.api.SyncTrigger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private class FakeAppLockManager(private val method: LockMethod?) : AppLockManager {
    override val isSessionUnlocked: StateFlow<Boolean> = MutableStateFlow(true)
    override suspend fun isLockConfigured(): Boolean = method != null
    override suspend fun currentLockMethod(): LockMethod? = method
    override suspend fun setupBiometricLock(): Result<Unit> = Result.success(Unit)
    override suspend fun setupPinLock(pin: CharArray, method: LockMethod): Result<Unit> = Result.success(Unit)
    override suspend fun unlockWithPin(pin: CharArray): Result<Unit> = Result.success(Unit)
    override fun lockSession() = Unit
}

private class FakeCipherManager : CipherManager {
    override suspend fun encryptData(data: ByteArray) = EncryptedData(data, ByteArray(12))
    override suspend fun decryptData(body: ByteArray, iv: ByteArray): Result<ByteArray> = Result.success(body)
    override suspend fun canAuthenticate(): CanAuthenticate = CanAuthenticate.YES
}

private class FakeBackupManager(private val report: SyncReport) : BackupManager {
    var syncNowCalls = 0
    var lastTrigger: SyncTrigger? = null

    override val backupState: StateFlow<BackupState> = MutableStateFlow(BackupState.NotConfigured)
    override val syncStatus: StateFlow<SyncStatus> = MutableStateFlow(SyncStatus.Disabled)
    override val issues = emptyFlow<List<SyncIssue>>()
    override val notBackedUpCount = emptyFlow<Int>()

    override suspend fun refreshState() = Unit
    override suspend fun saveBackupKey(code: CharArray): Result<Unit> = Result.success(Unit)
    override fun generateBackupCode(): String = ""
    override suspend fun linkAccount(host: BackupAuthHost, alias: String): Result<String> = Result.success("")
    override suspend fun generateKeyAndLinkAccount(
        host: BackupAuthHost, code: CharArray, alias: String
    ): Result<String> = Result.success("")

    override suspend fun listVaultAliases(host: BackupAuthHost): Result<List<String>> = Result.success(emptyList())
    override suspend fun deleteVaultAndLinkAccount(
        host: BackupAuthHost, code: CharArray, alias: String
    ): Result<String> = Result.success("")

    override suspend fun deleteVaultAndLink(host: BackupAuthHost, alias: String): Result<String> = Result.success("")
    override suspend fun unlockWithCode(host: BackupAuthHost, code: CharArray): Result<Unit> = Result.success(Unit)
    override fun lockBackupKey() = Unit
    override suspend fun revealStoredCode(): Result<CharArray> = Result.success(CharArray(0))
    override suspend fun changeBackupKey(
        host: BackupAuthHost, oldCode: CharArray, newCode: CharArray
    ): Result<Unit> = Result.success(Unit)

    override suspend fun disableBackup(): Result<Unit> = Result.success(Unit)

    override suspend fun syncNow(host: BackupAuthHost, cipherManager: CipherManager, trigger: SyncTrigger): SyncReport {
        syncNowCalls++
        lastTrigger = trigger
        return report
    }

    override suspend fun resolveIssue(
        secretId: String, resolution: ConflictResolution, host: BackupAuthHost, cipherManager: CipherManager
    ): Result<Unit> = Result.success(Unit)

    override suspend fun previewConflict(secretId: String, cipherManager: CipherManager): Result<ConflictPreview> =
        Result.failure(UnsupportedOperationException())

    override suspend fun retryAllFailed(host: BackupAuthHost, cipherManager: CipherManager): SyncReport = report
}

@RunWith(AndroidJUnit4::class)
class BackupSyncWorkerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun buildWorker(backupManager: FakeBackupManager, appLockManager: FakeAppLockManager): BackupSyncWorker =
        TestListenableWorkerBuilder<BackupSyncWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context, workerClassName: String, workerParameters: WorkerParameters
                ) = BackupSyncWorker(appContext, workerParameters, backupManager, FakeCipherManager(), appLockManager)
            })
            .build()

    @Test
    fun doWork_biometricLockMethod_callsSyncNowWithScheduledTrigger() = runBlocking {
        val backupManager = FakeBackupManager(emptyReport())
        val worker = buildWorker(backupManager, FakeAppLockManager(LockMethod.BIOMETRIC))

        val result = worker.doWork()

        assertEquals(1, backupManager.syncNowCalls)
        assertEquals(SyncTrigger.SCHEDULED, backupManager.lastTrigger)
        assertTrue(result is androidx.work.ListenableWorker.Result.Success)
    }

    @Test
    fun doWork_pinLockMethod_skipsSyncEntirely() = runBlocking {
        val backupManager = FakeBackupManager(emptyReport())
        val worker = buildWorker(backupManager, FakeAppLockManager(LockMethod.PIN))

        val result = worker.doWork()

        assertEquals(0, backupManager.syncNowCalls)
        assertTrue(result is androidx.work.ListenableWorker.Result.Success)
    }

    @Test
    fun doWork_noLockConfigured_skipsSyncEntirely() = runBlocking {
        val backupManager = FakeBackupManager(emptyReport())
        val worker = buildWorker(backupManager, FakeAppLockManager(null))

        val result = worker.doWork()

        assertEquals(0, backupManager.syncNowCalls)
        assertTrue(result is androidx.work.ListenableWorker.Result.Success)
    }

    @Test
    fun doWork_syncReportsFailures_requestsRetry() = runBlocking {
        val backupManager = FakeBackupManager(emptyReport(failed = 1))
        val worker = buildWorker(backupManager, FakeAppLockManager(LockMethod.BIOMETRIC))

        val result = worker.doWork()

        assertTrue(result is androidx.work.ListenableWorker.Result.Retry)
    }

    private fun emptyReport(failed: Int = 0) = SyncReport(0, 0, 0, failed, 0, 0L)
}
