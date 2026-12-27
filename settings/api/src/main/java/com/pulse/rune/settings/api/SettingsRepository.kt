package com.pulse.rune.settings.api

import kotlinx.coroutines.flow.StateFlow

interface SettingsRepository {
    val themePreference: StateFlow<ThemePreference>
}