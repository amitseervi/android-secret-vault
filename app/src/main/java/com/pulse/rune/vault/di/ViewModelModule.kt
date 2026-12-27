package com.pulse.rune.vault.di

import com.pulse.rune.core.ui.viewmodels.backup.BackupViewModel
import com.pulse.rune.core.ui.viewmodels.detail.DetailViewModel
import com.pulse.rune.core.ui.viewmodels.devoptions.DeveloperOptionsViewModel
import com.pulse.rune.core.ui.viewmodels.home.HomeViewModel
import com.pulse.rune.core.ui.viewmodels.onboarding.OnboardingViewModel
import com.pulse.rune.core.ui.viewmodels.settings.SettingsViewModel
import com.pulse.rune.core.ui.viewmodels.unlock.UnlockPinViewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

val viewModelModule = module {
    viewModelOf(::HomeViewModel)
    viewModelOf(::DetailViewModel)
    viewModelOf(::SettingsViewModel)
    viewModelOf(::BackupViewModel)
    viewModelOf(::DeveloperOptionsViewModel)
    viewModelOf(::OnboardingViewModel)
    viewModelOf(::UnlockPinViewModel)
}