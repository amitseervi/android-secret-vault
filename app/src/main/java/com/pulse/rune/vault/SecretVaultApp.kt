package com.pulse.rune.vault

import android.app.Application
import androidx.work.Configuration
import com.pulse.rune.vault.di.analyticsModule
import com.pulse.rune.vault.di.backupModule
import com.pulse.rune.vault.di.cipherModule
import com.pulse.rune.vault.di.storeModule
import com.pulse.rune.vault.di.utilityModule
import com.pulse.rune.vault.di.viewModelModule
import com.pulse.rune.vault.work.KoinWorkerFactory
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import timber.log.Timber

class SecretVaultApp : Application(), Configuration.Provider {
    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.LOGGING_ENABLED) {
            Timber.plant(Timber.DebugTree())
        }
        startKoin {
            androidContext(this@SecretVaultApp)
            modules(utilityModule, cipherModule, viewModelModule, storeModule, analyticsModule, backupModule)
        }
    }

    // The default WorkManagerInitializer provider is removed from the
    // manifest (see AndroidManifest.xml) - this on-demand Configuration is
    // what lets WorkManager still initialize itself, lazily, on first
    // WorkManager.getInstance() call, with a Koin-aware WorkerFactory.
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(KoinWorkerFactory()).build()
}