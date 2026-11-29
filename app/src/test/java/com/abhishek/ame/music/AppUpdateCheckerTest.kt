package com.abhishek.ame.music

import com.abhishek.ame.music.data.AppUpdateChecker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckerTest {

    @Test
    fun `semver prerelease ordering respects alpha beta rc and numeric parts`() {
        assertTrue(AppUpdateChecker.isNewer("1.0.0-beta.1", "1.0.0-alpha.2"))
        assertTrue(AppUpdateChecker.isNewer("1.0.0-rc.1", "1.0.0-beta.9"))
        assertTrue(AppUpdateChecker.isNewer("1.0.0", "1.0.0-rc.1"))
        assertFalse(AppUpdateChecker.isNewer("1.0.0-rc.1", "1.0.0"))
        assertTrue(AppUpdateChecker.isNewer("1.0.0-beta.10", "1.0.0-beta.1.2"))
        assertFalse(AppUpdateChecker.isNewer("1.0.0-beta.1.2", "1.0.0-beta.10"))
    }
}

