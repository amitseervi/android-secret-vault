package com.pulse.rune.vault.di

import com.pulse.rune.store.api.AppLockSettingsStore
import com.pulse.rune.store.api.DataStore
import com.pulse.rune.store.api.SettingsRepository
import com.pulse.rune.store.api.SyncDataStore
import com.pulse.rune.store.core.AppLockSettingsStoreImpl
import com.pulse.rune.store.core.DataStoreFactory
import com.pulse.rune.store.core.DataStoreImpl
import com.pulse.rune.store.core.SettingsRepositoryImpl
import com.pulse.rune.store.core.SyncDataStoreImpl
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.module

val storeModule = module {
    singleOf(::DataStoreFactory)
    singleOf(::DataStoreImpl) bind DataStore::class
    singleOf(::SettingsRepositoryImpl) bind SettingsRepository::class
    singleOf(::SyncDataStoreImpl) bind SyncDataStore::class
    singleOf(::AppLockSettingsStoreImpl) bind AppLockSettingsStore::class
}