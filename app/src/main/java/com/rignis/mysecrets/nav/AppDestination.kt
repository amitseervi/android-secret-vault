package com.rignis.mysecrets.nav

sealed class AppDestination(val route: String) {
    data object Onboarding : AppDestination("onboarding")

    data object UnlockPin : AppDestination("unlock_pin")

    data object Home : AppDestination("home")

    data object Detail : AppDestination("detail?id={id}")

    data object About : AppDestination("about")

    data object Setting : AppDestination("setting")

    data object OpenSourceLicences : AppDestination("licences")

    data object CloudBackup : AppDestination("cloud_backup")

    data object SyncIssues : AppDestination("sync_issues")

    data object DeveloperOptions : AppDestination("developer_options")
}