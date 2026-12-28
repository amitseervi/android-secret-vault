package com.pulse.rune.vault.di

import com.pulse.rune.mysecret.analytics.api.Analytics
import com.pulse.rune.mysecret.analytics.api.AnalyticsEvent
import com.pulse.rune.mysecret.analytics.api.ParamBuilder
import com.pulse.rune.vault.BuildConfig
import com.pulse.rune.mysecret.analytics.core.FirebaseAnalyticsImpl
import org.koin.dsl.bind
import org.koin.dsl.module

val analyticsModule = module {
    single {
        // Screenshot-bot runs must not pollute real usage analytics.
        if (BuildConfig.STORE_SHOTS) {
            object : Analytics {
                override fun logEvent(event: AnalyticsEvent, builder: ParamBuilder.() -> Unit) = Unit
            }
        } else {
            FirebaseAnalyticsImpl()
        }
    } bind Analytics::class
}