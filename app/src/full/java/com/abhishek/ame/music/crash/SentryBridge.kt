package com.abhishek.ame.music.crash

import android.app.Application
import com.abhishek.ame.music.BuildConfig
import com.abhishek.ame.music.data.settings.AppSettings
import io.sentry.Sentry
import io.sentry.SentryOptions
import io.sentry.android.core.SentryAndroid

/**
 * Crash-reporting bridge for full builds backed by Sentry.
 */
object SentryBridge {
    fun init(app: Application) {
        val dsn = BuildConfig.SENTRY_DSN
        if (dsn.isBlank()) return

        SentryAndroid.init(app) { options ->
            options.dsn = dsn
            // Privacy first: strip PII and sensitive context
            options.isSendDefaultPii = false
            // Crash reporting only: disable performance profiling & tracing
            options.tracesSampleRate = 0.0
            options.isEnableUserInteractionTracing = false
            options.isEnableUserInteractionBreadcrumbs = false
            options.isEnableAutoSessionTracking = false
            // Respect user choice: drop events if crash reporting is toggled off
            options.beforeSend = SentryOptions.BeforeSendCallback { event, _ ->
                if (AppSettings.automaticCrashReporting.value) event else null
            }
        }
    }

    fun captureException(throwable: Throwable) {
        Sentry.captureException(throwable)
    }
}
