package com.mediahub.grabber

import com.mediahub.grabber.engine.AppUpdater
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterVersionTest {
    @Test
    fun xenon_version_name_compares_as_its_numeric_stable_version() {
        assertTrue(AppUpdater.isNewer("4.4.2", "4.4.1"))
        assertFalse(AppUpdater.isNewer("4.4.2", "4.4.2 Xenon"))
        assertFalse(AppUpdater.isNewer("4.4.1", "4.4.2 Xenon"))
    }
}
