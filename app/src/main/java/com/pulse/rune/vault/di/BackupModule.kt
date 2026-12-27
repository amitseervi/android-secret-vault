package com.pulse.rune.vault.di

import com.pulse.rune.backup.api.BackgroundSyncScheduler
import com.pulse.rune.backup.api.BackupManager
import com.pulse.rune.backup.api.BackupStager
import com.pulse.rune.backup.api.DevBackupSettings
import com.pulse.rune.backup.core.auth.GoogleAccountAuthenticator
import com.pulse.rune.backup.core.auth.GoogleAccountAuthenticatorImpl
import com.pulse.rune.backup.core.code.BackupCodeStore
import com.pulse.rune.backup.core.crypto.BackupKeyHolder
import com.pulse.rune.backup.core.dev.DevBackupSettingsImpl
import com.pulse.rune.backup.core.dev.FakeGoogleAccountAuthenticator
import com.pulse.rune.backup.core.dev.LocalFolderDriveClient
import com.pulse.rune.backup.core.drive.DriveClient
import com.pulse.rune.backup.core.drive.DriveClientImpl
import com.pulse.rune.backup.core.manager.BackupManagerImpl
import com.pulse.rune.backup.core.meta.VaultMetaStore
import com.pulse.rune.backup.core.stage.BackupStagerImpl
import com.pulse.rune.backup.core.sync.SyncEngine
import com.pulse.rune.backup.core.sync.WorkManagerSyncScheduler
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
