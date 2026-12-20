package com.rignis.mysecrets.di

import com.rignis.auth.data.AppLockManagerImpl
import com.rignis.auth.data.CipherManagerImpl
import com.rignis.auth.data.DekHolder
import com.rignis.auth.data.HeadlessCipherManager
import com.rignis.auth.data.KeystoreEncryptor
import com.rignis.auth.domain.AppLockManager
import com.rignis.auth.domain.CipherManager
import org.koin.androidx.scope.dsl.activityScope
import org.koin.core.module.dsl.singleOf
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module

val HEADLESS_CIPHER_MANAGER = named("headless")

val cipherModule = module {
    singleOf(::DekHolder)
    single { AppLockManagerImpl(get(), get()) } bind AppLockManager::class
    singleOf(::KeystoreEncryptor)

    // Used only by the background WorkManager sync job (no Activity, so the
    // real activity-scoped CipherManagerImpl can't be built there).
    single(HEADLESS_CIPHER_MANAGER) { HeadlessCipherManager(get()) } bind CipherManager::class

    activityScope {
        scoped {
            CipherManagerImpl(get(), get(), get(), get(), get())
        } bind CipherManager::class
    }
}