package com.rignis.mysecrets

import android.app.Application
import androidx.work.Configuration
import com.rignis.mysecrets.di.analyticsModule
import com.rignis.mysecrets.di.backupModule
import com.rignis.mysecrets.di.cipherModule
import com.rignis.mysecrets.di.storeModule
import com.rignis.mysecrets.di.utilityModule
import com.rignis.mysecrets.di.viewModelModule
import com.rignis.mysecrets.work.KoinWorkerFactory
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