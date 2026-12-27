package com.pulse.rune.vault.di

import com.pulse.rune.mysecret.analytics.api.Analytics
import com.pulse.rune.mysecret.analytics.core.FirebaseAnalyticsImpl
import org.koin.dsl.bind
import org.koin.dsl.module

val analyticsModule = module {
    single {
        FirebaseAnalyticsImpl()
    } bind Analytics::class
}