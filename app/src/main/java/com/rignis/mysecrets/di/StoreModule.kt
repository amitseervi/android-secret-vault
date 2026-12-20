package com.rignis.mysecrets.di

import com.rignis.store.api.AppLockSettingsStore
import com.rignis.store.api.DataStore
import com.rignis.store.api.SettingsRepository
import com.rignis.store.api.SyncDataStore
import com.rignis.store.core.AppLockSettingsStoreImpl
import com.rignis.store.core.DataStoreFactory
import com.rignis.store.core.DataStoreImpl
import com.rignis.store.core.SettingsRepositoryImpl
import com.rignis.store.core.SyncDataStoreImpl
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