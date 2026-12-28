package com.pulse.rune.vault

import android.content.Intent
import com.pulse.rune.auth.domain.AppLockManager
import com.pulse.rune.auth.domain.CipherManager
import com.pulse.rune.store.api.DataStore
import com.pulse.rune.store.api.EncryptedDataEntry
import kotlinx.coroutines.flow.first

/**
 * Bot-only setup for the Play Store screenshot tool (tools/store-screenshots).
 * Only ever called when BuildConfig.AUTOMATION is true (the `automation`
 * build type), driven by launch-intent extras:
 *
 *   adb shell am start -n com.pulse.rune.vault.auto/com.pulse.rune.vault.MainActivity \
 *       --ez automation_skip_onboarding true --ez automation_seed true
 *
 * All sample data below is made up.
 */
object AutomationBootstrap {
    const val EXTRA_SKIP_ONBOARDING = "automation_skip_onboarding"
    const val EXTRA_SEED = "automation_seed"

    private val demoSecrets = listOf(
        "Netflix" to "demo-password-1",
        "Home Wi-Fi" to "demo-wifi-passphrase",
        "GitHub" to "demo-token-0000",
        "Online banking" to "demo-pin-0000",
        "Gym locker" to "0000",
    )

    suspend fun run(
        intent: Intent,
        appLockManager: AppLockManager,
        dataStore: DataStore,
        cipherManager: CipherManager,
    ) {
        if (intent.getBooleanExtra(EXTRA_SKIP_ONBOARDING, false) && !appLockManager.isLockConfigured()) {
            appLockManager.setupBiometricLock()
        }
        if (intent.getBooleanExtra(EXTRA_SEED, false) && dataStore.getAllData().first().isEmpty()) {
            demoSecrets.forEach { (title, body) ->
                val encrypted = cipherManager.encryptData(body.toByteArray())
                dataStore.insertItem(EncryptedDataEntry(title, encrypted.encryptedBody, encrypted.iv))
            }
        }
    }
}
