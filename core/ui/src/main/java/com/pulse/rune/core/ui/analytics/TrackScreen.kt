package com.pulse.rune.core.ui.analytics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.pulse.rune.mysecret.analytics.api.Analytics
import com.pulse.rune.mysecret.analytics.api.AnalyticsEvent
import com.pulse.rune.mysecret.analytics.api.AnalyticsParam

@Composable
fun TrackScreen(analytics: Analytics, screenName: String) {
    DisposableEffect(Unit) {
        analytics.logEvent(AnalyticsEvent.ScreenView) {
            param(AnalyticsParam.ScreenName, screenName)
        }
        onDispose {
            analytics.logEvent(AnalyticsEvent.ScreenExit) {
                param(AnalyticsParam.ScreenName, screenName)
            }
        }
    }
}