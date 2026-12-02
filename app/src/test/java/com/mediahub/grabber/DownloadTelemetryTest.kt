package com.mediahub.grabber

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadTelemetryTest {
    @Test fun parsesProgressSpeed() {
        assertEquals("1.24MiB/s", DownloadTelemetry.speed("[download] 42% at 1.24MiB/s ETA 00:10"))
        assertEquals("98KiB/s", DownloadTelemetry.speed("[download] at 98 KiB/s"))
        assertEquals("450B/s", DownloadTelemetry.speed("[download] at 450B/s"))
        assertEquals("", DownloadTelemetry.speed("[download] waiting"))
    }
}
