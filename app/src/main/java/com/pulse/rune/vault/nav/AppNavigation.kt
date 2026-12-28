package com.pulse.rune.vault.nav

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.pulse.rune.auth.domain.CipherManager
import com.pulse.rune.core.ui.routes.about.AboutRoute
import com.pulse.rune.core.ui.routes.backup.CloudBackupRoute
import com.pulse.rune.core.ui.routes.backup.SyncIssuesRoute
import com.pulse.rune.core.ui.routes.backup.rememberShowBackupWarning
import com.pulse.rune.core.ui.routes.detail.DetailRoute
import com.pulse.rune.core.ui.routes.devoptions.DeveloperOptionsRoute
import com.pulse.rune.core.ui.routes.home.HomeRoute
import com.pulse.rune.core.ui.routes.home.HomeScreenDrawer
import com.pulse.rune.core.ui.routes.licenses.LicensesRoute
import com.pulse.rune.core.ui.routes.onboarding.OnboardingRoute
import com.pulse.rune.core.ui.routes.settings.SettingsRoute
import com.pulse.rune.core.ui.routes.unlock.UnlockPinRoute
import com.pulse.rune.core.ui.viewmodels.backup.BackupViewModel
import com.pulse.rune.core.ui.viewmodels.detail.DetailViewModel
import com.pulse.rune.core.ui.viewmodels.devoptions.DeveloperOptionsViewModel
import com.pulse.rune.core.ui.viewmodels.home.HomeViewModel
import com.pulse.rune.core.ui.viewmodels.onboarding.OnboardingViewModel
import com.pulse.rune.core.ui.viewmodels.settings.SettingsViewModel
import com.pulse.rune.core.ui.viewmodels.unlock.UnlockPinViewModel
import com.pulse.rune.vault.BuildConfig
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun AppNavigation(
    navController: NavHostController = rememberNavController(),
    startDestination: String = AppDestination.Home.route
) {
    LocalActivity.current as Activity
    NavHost(navController, startDestination) {
        composable(AppDestination.Onboarding.route) {
            val onboardingViewModel: OnboardingViewModel = koinViewModel()
            OnboardingRoute(
                viewModel = onboardingViewModel,
                cipherManager = koinInject(),
                clipBoardHandler = koinInject(),
                analytics = koinInject(),
                onComplete = {
                    navController.navigate(AppDestination.Home.route) {
                        popUpTo(AppDestination.Onboarding.route) { inclusive = true }
                    }
                }
            )
        }

        composable(AppDestination.UnlockPin.route) {
            val unlockViewModel: UnlockPinViewModel = koinViewModel()
            UnlockPinRoute(
                viewModel = unlockViewModel,
                onUnlocked = {
                    navController.navigate(AppDestination.Home.route) {
                        popUpTo(AppDestination.UnlockPin.route) { inclusive = true }
                    }
                }
            )
        }

        composable(AppDestination.Home.route) {
            val viewModel: HomeViewModel = koinViewModel()
            val homeBackupViewModel: BackupViewModel = koinViewModel()
            HomeScreenDrawer(showBackupWarning = rememberShowBackupWarning(homeBackupViewModel), navigateToSetting = {
                navController.navigate(AppDestination.Setting.route)
            }, navigateToAbout = {
                navController.navigate(AppDestination.About.route)
            }, navigateToOss = {
                navController.navigate(AppDestination.OpenSourceLicences.route)
            }) { modifier, openDrawer ->
                HomeRoute(
                    viewModel,
                    backupViewModel = homeBackupViewModel,
                    cipherManager = koinInject(),
                    navigateToAddSecret = {
                        navController.navigate("detail")
                    },
                    { id ->
                        navController.navigate("detail?id=$id")
                    },
                    openDrawer,
                    analytics = koinInject(),
                )
            }
        }

        composable(
            AppDestination.Detail.route, arguments = listOf(
                navArgument("id") {
                    type = NavType.StringType
                    defaultValue = null   // makes it truly optional
                    nullable = true
                })
        ) { backStack ->
            val id = backStack.arguments?.getString("id")
            val viewModel: DetailViewModel = koinViewModel()
            if (id.isNullOrEmpty()) {
                viewModel.initializeForNewEntry()
            } else {
                viewModel.initializeWithEditMode(id)
            }
            val cipherManager: CipherManager = koinInject<CipherManager>()
            DetailRoute(viewModel, cipherManager, viewModel::onAction, onNavigateBack = {
                navController.navigateUp()
            }, koinInject())
        }

        composable(AppDestination.About.route) {
            AboutRoute({ navController.navigateUp() }, koinInject(), koinInject())
        }

        composable(AppDestination.OpenSourceLicences.route) {
            LicensesRoute({ navController.navigateUp() }, koinInject())
        }

        composable(AppDestination.Setting.route) {
            val settingViewModel: SettingsViewModel = koinViewModel()
            val settingsBackupViewModel: BackupViewModel = koinViewModel()
            SettingsRoute(settingViewModel, {
                navController.navigateUp()
            }, koinInject(), onNavigateToCloudBackup = {
                navController.navigate(AppDestination.CloudBackup.route)
            }, showBackupWarning = rememberShowBackupWarning(settingsBackupViewModel), isDebugBuild = BuildConfig.DEBUG && !BuildConfig.STORE_SHOTS, onNavigateToDeveloperOptions = {
                navController.navigate(AppDestination.DeveloperOptions.route)
            })
        }

        composable(AppDestination.DeveloperOptions.route) {
            val developerOptionsViewModel: DeveloperOptionsViewModel = koinViewModel()
            DeveloperOptionsRoute(developerOptionsViewModel, onBack = { navController.navigateUp() })
        }

        composable(AppDestination.CloudBackup.route) {
            val backupViewModel: BackupViewModel = koinViewModel()
            CloudBackupRoute(
                viewModel = backupViewModel,
                cipherManager = koinInject(),
                clipBoardHandler = koinInject(),
                analytics = koinInject(),
                onBack = { navController.navigateUp() },
                onViewIssues = { navController.navigate(AppDestination.SyncIssues.route) }
            )
        }

        composable(AppDestination.SyncIssues.route) {
            val backupViewModel: BackupViewModel = koinViewModel()
            SyncIssuesRoute(
                viewModel = backupViewModel,
                cipherManager = koinInject(),
                analytics = koinInject(),
                onBack = { navController.navigateUp() }
            )
        }
    }
}