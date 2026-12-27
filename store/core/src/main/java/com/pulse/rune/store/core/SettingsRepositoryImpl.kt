package com.pulse.rune.store.core

import com.pulse.rune.store.api.SettingsRepository
import com.pulse.rune.store.api.UserThemePreference
import com.pulse.rune.store.core.local.UserSetting
import com.pulse.rune.store.core.local.UserSettingKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class SettingsRepositoryImpl(private val databaseFactory: DataStoreFactory) : SettingsRepository {
    override val userPreferredTheme: Flow<UserThemePreference>
        get() = databaseFactory.db.userSettingDao().getUserSetting(UserSettingKey.PREFERRED_THEME)
            .map { it?.let { UserThemePreference.valueOf(it.value) } ?: UserThemePreference.SYSTEM }

    override suspend fun updateTheme(themePref: UserThemePreference) {
        databaseFactory.db.userSettingDao()
            .insert(UserSetting(UserSettingKey.PREFERRED_THEME, themePref.name))
    }
}