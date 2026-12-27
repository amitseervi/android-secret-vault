package com.pulse.rune.vault.config

import com.pulse.rune.core.ui.routes.about.VersionDetailProvider
import com.pulse.rune.vault.BuildConfig

class VersionDetailProviderImpl : VersionDetailProvider {
    override val versionName: String
        get() = BuildConfig.VERSION_NAME
}