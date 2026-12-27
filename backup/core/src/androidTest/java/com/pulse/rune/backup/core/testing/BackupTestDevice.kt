package com.pulse.rune.backup.core.testing

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.room.Room
import com.pulse.rune.auth.domain.CipherManager
import com.pulse.rune.backup.api.BackgroundSyncScheduler
import com.pulse.rune.backup.api.BackupAuthHost
import com.pulse.rune.backup.api.BackupManager
import com.pulse.rune.backup.core.auth.GoogleAccountAuthenticator
import com.pulse.rune.backup.core.code.BackupCodeStore
import com.pulse.rune.backup.core.crypto.BackupKeyHolder
import com.pulse.rune.backup.core.dev.FakeGoogleAccountAuthenticator
import com.pulse.rune.backup.core.drive.DriveClient
import com.pulse.rune.backup.core.manager.BackupManagerImpl
import com.pulse.rune.backup.core.meta.VaultMetaStore
import com.pulse.rune.backup.core.stage.BackupStagerImpl
import com.pulse.rune.backup.core.sync.SyncEngine
import com.pulse.rune.common.ExecutorFactory
import com.pulse.rune.store.api.EncryptedDataEntry
import com.pulse.rune.store.api.SavedSecretRef
import com.pulse.rune.store.core.DataStoreFactory
import com.pulse.rune.store.core.DataStoreImpl
import com.pulse.rune.store.core.SyncDataStoreImpl
import com.pulse.rune.store.core.local.SecretRoomDatabase
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.Executor

class ImmediateExecutorFactory : ExecutorFactory {
    override val mainExecutor: Executor = Executor { it.run() }
    override val backgroundExecutor: Executor = Executor { it.run() }
    override val mainDispatcher = Dispatchers.Unconfined
    override val backgroundDispatcher = Dispatchers.Unconfined
}

// Tracks calls instead of touching real WorkManager - these integration
// tests care that BackupManagerImpl schedules/cancels at the right moments,
// not about WorkManager itself (that's BackupSyncWorkerTest's job).
class RecordingSyncScheduler : BackgroundSyncScheduler {
    var scheduleCalls = 0
        private set
    var cancelCalls = 0
        private set

    override fun schedule() {
        scheduleCalls++
    }

    override fun cancel() {
        cancelCalls++
    }
}

class TestBackupAuthHost(context: Context) : BackupAuthHost {
    override val context: Context = context.applicationContext

    // No UI exists in an instrumented test process either - matches
    // HeadlessBackupAuthHost's behavior, and is never exercised here since
    // FakeGoogleAccountAuthenticator never requests a resolution anyway.
    override suspend fun launchResolution(pendingIntent: PendingIntent): Intent? = null
}

// One simulated device: its own in-memory Room DB (DataStore/SyncDataStore),
// its own in-memory-only backup key holder, and its own dedicated Keystore
// alias for local secret-content encryption - but sharing the [driveClient]
// instance passed in with any other BackupTestDevice built against the same
// one, exactly mirroring how two real devices share one Drive account.
class BackupTestDevice(
    context: Context,
    driveClient: DriveClient,
    cipherKeyAlias: String,
    authenticator: GoogleAccountAuthenticator = FakeGoogleAccountAuthenticator()
) {
    private val db = Room.inMemoryDatabaseBuilder(context, SecretRoomDatabase::class.java).build()
    private val executorFactory = ImmediateExecutorFactory()
    private val dataStoreFactory = DataStoreFactory.forTesting(db)

    val dataStore = DataStoreImpl(dataStoreFactory, executorFactory)
    val syncDataStore = SyncDataStoreImpl(dataStoreFactory, executorFactory)
    val keyHolder = BackupKeyHolder()
    val syncScheduler = RecordingSyncScheduler()
    val cipherManager: CipherManager = RealKeystoreCipherManager(cipherKeyAlias)
    val host: BackupAuthHost = TestBackupAuthHost(context)

    private val backupStager = BackupStagerImpl(keyHolder, syncDataStore)
    private val syncEngine = SyncEngine(driveClient, syncDataStore, keyHolder)
    private val vaultMetaStore = VaultMetaStore(driveClient)
    private val codeStore = BackupCodeStore(syncDataStore)

    val manager: BackupManager = BackupManagerImpl(
        authenticator = authenticator,
        vaultMetaStore = vaultMetaStore,
        keyHolder = keyHolder,
        backupStager = backupStager,
        syncEngine = syncEngine,
        syncDataStore = syncDataStore,
        dataStore = dataStore,
        codeStore = codeStore,
        syncScheduler = syncScheduler
    )

    // Mirrors what DetailViewModel does in production: encrypt locally for
    // on-device storage, then separately stage the plaintext for backup -
    // syncNow itself never re-derives plaintext for a normal (non-tombstone)
    // push, by design (see BackupStager's doc comment).
    suspend fun createSecret(title: String, body: String): SavedSecretRef {
        val encrypted = cipherManager.encryptData(body.toByteArray())
        val ref = dataStore.insertItem(EncryptedDataEntry(title, encrypted.encryptedBody, encrypted.iv))
        backupStager.stageFor(ref.id, ref.version, title, body.toByteArray())
        return ref
    }

    suspend fun editSecret(id: String, title: String, body: String): SavedSecretRef {
        val encrypted = cipherManager.encryptData(body.toByteArray())
        val ref = dataStore.updateExisting(id, EncryptedDataEntry(title, encrypted.encryptedBody, encrypted.iv))
        backupStager.stageFor(ref.id, ref.version, title, body.toByteArray())
        return ref
    }

    suspend fun deleteSecret(id: String) {
        dataStore.deleteDataById(id)
        backupStager.stageAllPendingTombstones()
    }

    suspend fun readSecretBody(id: String): String? {
        val item = dataStore.getDataById(id) ?: return null
        return cipherManager.decryptData(item.encryptedBody, item.initializationVector).getOrThrow().let { String(it) }
    }

    suspend fun readSecretTitle(id: String): String? = dataStore.getDataById(id)?.title

    fun close() {
        db.close()
    }
}
