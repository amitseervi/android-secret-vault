package com.rignis.store.core

import com.rignis.common.ExecutorFactory
import com.rignis.store.api.AppLockSettingsStore
import com.rignis.store.core.local.UserSetting
import com.rignis.store.core.local.UserSettingKey
import kotlinx.coroutines.withContext

class AppLockSettingsStoreImpl(
    private val dataStoreFactory: DataStoreFactory, private val executorFactory: ExecutorFactory
) : AppLockSettingsStore {

    private val settingDao get() = dataStoreFactory.db.userSettingDao()

    override suspend fun lockMethod(): String? = withContext(executorFactory.backgroundDispatcher) {
        settingDao.getUserSettingOnce(UserSettingKey.APP_LOCK_METHOD)?.value
    }

    override suspend fun saveLockMethod(method: String) = withContext(executorFactory.backgroundDispatcher) {
        settingDao.insert(UserSetting(UserSettingKey.APP_LOCK_METHOD, method))
    }

    override suspend fun pinMetaJson(): String? = withContext(executorFactory.backgroundDispatcher) {
        settingDao.getUserSettingOnce(UserSettingKey.APP_LOCK_PIN_META)?.value
    }

    override suspend fun savePinMetaJson(json: String) = withContext(executorFactory.backgroundDispatcher) {
        settingDao.insert(UserSetting(UserSettingKey.APP_LOCK_PIN_META, json))
    }

    override suspend fun clearAppLock() = withContext(executorFactory.backgroundDispatcher) {
        settingDao.delete(UserSettingKey.APP_LOCK_METHOD)
        settingDao.delete(UserSettingKey.APP_LOCK_PIN_META)
    }
}
