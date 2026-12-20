package com.rignis.mysecrets.di

import com.rignis.backup.api.BackgroundSyncScheduler
import com.rignis.backup.api.BackupManager
import com.rignis.backup.api.BackupStager
import com.rignis.backup.api.DevBackupSettings
import com.rignis.backup.core.auth.GoogleAccountAuthenticator
import com.rignis.backup.core.auth.GoogleAccountAuthenticatorImpl
import com.rignis.backup.core.code.BackupCodeStore
import com.rignis.backup.core.crypto.BackupKeyHolder
import com.rignis.backup.core.dev.DevBackupSettingsImpl
import com.rignis.backup.core.dev.FakeGoogleAccountAuthenticator
import com.rignis.backup.core.dev.LocalFolderDriveClient
import com.rignis.backup.core.drive.DriveClient
import com.rignis.backup.core.drive.DriveClientImpl
import com.rignis.backup.core.manager.BackupManagerImpl
import com.rignis.backup.core.meta.VaultMetaStore
import com.rignis.backup.core.stage.BackupStagerImpl
import com.rignis.backup.core.sync.SyncEngine
import com.rignis.backup.core.sync.WorkManagerSyncScheduler
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.bind
import org.koin.dsl.module

val backupModule = module {
    single { DevBackupSettingsImpl(androidContext()) } bind DevBackupSettings::class
    // Read once per process start, not per call - flipping the dev toggle
    // always requires an app restart to take effect, never mid-session,
    // which keeps BackupManagerImpl/keyHolder from ever straddling both
    // backends in the same session.
    single {
        if (get<DevBackupSettings>().isUsingLocalDriveBackend()) FakeGoogleAccountAuthenticator()
        else GoogleAccountAuthenticatorImpl()
    } bind GoogleAccountAuthenticator::class
    single {
        if (get<DevBackupSettings>().isUsingLocalDriveBackend()) LocalFolderDriveClient(androidContext())
        else DriveClientImpl()
    } bind DriveClient::class
    single { BackupKeyHolder() }
    single { VaultMetaStore(get()) }
    single { BackupCodeStore(get()) }
    single { BackupStagerImpl(get(), get()) } bind BackupStager::class
    single { SyncEngine(get(), get(), get()) }
    single { WorkManagerSyncScheduler(androidContext()) } bind BackgroundSyncScheduler::class
    single {
        BackupManagerImpl(
            authenticator = get(), vaultMetaStore = get(), keyHolder = get(),
            backupStager = get(), syncEngine = get(), syncDataStore = get(), dataStore = get(), codeStore = get(),
            syncScheduler = get()
        )
    } bind BackupManager::class
}
