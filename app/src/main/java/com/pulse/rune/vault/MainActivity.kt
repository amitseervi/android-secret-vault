package com.pulse.rune.vault

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.pulse.rune.auth.domain.AppLockManager
import com.pulse.rune.auth.domain.CipherManager
import com.pulse.rune.auth.domain.LockMethod
import com.pulse.rune.store.api.DataStore
import com.pulse.rune.vault.nav.AppDestination
import com.pulse.rune.vault.nav.AppNavigation
import com.pulse.rune.vault.ui.theme.AppTheme
import com.pulse.rune.store.api.SettingsRepository
import com.pulse.rune.store.api.UserThemePreference
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.android.scope.AndroidScopeComponent
import org.koin.androidx.scope.activityScope
import org.koin.compose.ComposeContextWrapper
import org.koin.compose.LocalKoinScope
import org.koin.compose.koinInject
import org.koin.core.annotation.KoinInternalApi
import org.koin.core.scope.Scope

class MainActivity : FragmentActivity(), AndroidScopeComponent {
    override val scope: Scope by activityScope()
    private val appLockManager: AppLockManager by inject()
    private val dataStore: DataStore by inject()

    // Resolved once, before the first frame, so the app never flashes Home
    // before onboarding when no lock is configured yet - the splash screen
    // stays up (see setKeepOnScreenCondition below) until this is non-null.
    private var startDestination by mutableStateOf<String?>(null)

    @OptIn(KoinInternalApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) { // Android 13 (API level 33)
                setRecentsScreenshotEnabled(false)
            }
        }
        installSplashScreen().setKeepOnScreenCondition { startDestination == null }
        lifecycleScope.launch {
            if (BuildConfig.STORE_SHOTS) {
                StoreShotsBootstrap.run(intent, appLockManager, dataStore, scope.get<CipherManager>())
            }
            // PIN/pattern mode keeps its derived key in memory only, for as
            // long as this process lives (DekHolder, never persisted) - a
            // fresh process always needs it re-entered here before Home,
            // even though the lock itself was already configured earlier.
            // Biometric mode has no such session: CipherManagerImpl prompts
            // per-operation instead, so it goes straight to Home.
            startDestination = when {
                !appLockManager.isLockConfigured() -> AppDestination.Onboarding.route
                appLockManager.currentLockMethod() in setOf(LockMethod.PIN, LockMethod.PATTERN) &&
                    !appLockManager.isSessionUnlocked.value -> AppDestination.UnlockPin.route

                else -> AppDestination.Home.route
            }
        }

        setContent {
            CompositionLocalProvider(LocalKoinScope provides ComposeContextWrapper(scope)) {
                val settingsRepository: SettingsRepository = koinInject()
                val themeState = settingsRepository.userPreferredTheme.collectAsStateWithLifecycle(
                    UserThemePreference.SYSTEM
                )
                AppTheme(themeState.value) {
                    startDestination?.let { AppNavigation(startDestination = it) }
                }
            }

        }
    }
}