package com.pulse.rune.backup.core.dev

import android.content.Context
import com.pulse.rune.backup.api.DevBackupSettings

class DevBackupSettingsImpl(private val context: Context) : DevBackupSettings {

    private val prefs get() = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun isUsingLocalDriveBackend(): Boolean = prefs.getBoolean(KEY_USE_LOCAL_DRIVE, false)

    override fun setUseLocalDriveBackend(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_USE_LOCAL_DRIVE, enabled).apply()
    }

    override fun clearLocalDriveData() {
        DevDriveFolder.dir(context).listFiles()?.forEach { it.delete() }
    }

    private companion object {
        const val PREFS_NAME = "dev_backup_settings"
        const val KEY_USE_LOCAL_DRIVE = "use_local_drive_backend"
    }
}
