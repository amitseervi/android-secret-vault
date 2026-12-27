package com.pulse.rune.vault.di

import com.pulse.rune.common.ExecutorFactory
import com.pulse.rune.core.ui.routes.about.VersionDetailProvider
import com.pulse.rune.core.ui.routes.detail.ClipBoardHandler
import com.pulse.rune.vault.config.VersionDetailProviderImpl
import com.pulse.rune.vault.schedulers.ExecutorFactoryImpl
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.module

val utilityModule = module {
    singleOf(::ExecutorFactoryImpl) bind ExecutorFactory::class
    singleOf(::ClipBoardHandler)
    singleOf(::VersionDetailProviderImpl) bind VersionDetailProvider::class
}

