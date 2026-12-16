package com.abhishek.ame.music.crash

import android.app.Application

/**
 * No-op crash-reporting bridge for F-Droid (FOSS) builds.
 */
object SentryBridge {
    fun init(app: Application) = Unit

    fun captureException(throwable: Throwable) = Unit
}
