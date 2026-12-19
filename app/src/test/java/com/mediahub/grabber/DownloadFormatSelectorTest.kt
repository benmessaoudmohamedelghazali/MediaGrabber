package com.mediahub.grabber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadFormatSelectorTest {
    @Test
    fun numericVideoItagKeepsExactChoiceThenFallsBackWithinSelectedHeight() {
        val job = Job(
            url = "https://www.youtube.com/watch?v=example",
            title = "Test",
            uploader = "YouTube",
            thumbnail = null,
            kind = Kind.VIDEO,
            qualityLabel = "1080p  HD",
            selector = "137+bestaudio[ext=m4a]/137+bestaudio"
        )
        assertEquals(
            "137+bestaudio[ext=m4a]/137+bestaudio/bv*[height<=1080]+ba/b[height<=1080]/b",
            DownloadFormatSelector.forYtDlp(job)
        )
    }

    @Test
    fun numericVideoItagWithoutHeightFallsBackToBestAvailable() {
        val job = Job(
            url = "https://www.youtube.com/watch?v=example",
            title = "Test",
            uploader = "YouTube",
            thumbnail = null,
            kind = Kind.VIDEO,
            qualityLabel = "Best available",
            selector = "18/best"
        )
        assertEquals("18/best/bv*+ba/b", DownloadFormatSelector.forYtDlp(job))
    }

    @Test
    fun numericAudioItagCanFallBackToAnyAvailableAudio() {
        val job = Job(
            url = "https://www.youtube.com/watch?v=example",
            title = "Test",
            uploader = "YouTube",
            thumbnail = null,
            kind = Kind.AUDIO,
            qualityLabel = "128k",
            selector = "140/bestaudio"
        )
        assertEquals("140/bestaudio/ba/b", DownloadFormatSelector.forYtDlp(job))
    }

    @Test
    fun semanticPresetAndProviderSelectorsAreNotChanged() {
        val preset = Job(url = "https://example.com/a", title = "Test", uploader = "", thumbnail = null,
            kind = Kind.VIDEO, qualityLabel = "720p", selector = "bv*[height<=720]+ba/b[height<=720]/b")
        val provider = Job(url = "https://example.com/a", title = "Test", uploader = "", thumbnail = null,
            kind = Kind.VIDEO, qualityLabel = "Best", selector = "tiktok-mp4")
        assertEquals(preset.selector, DownloadFormatSelector.forYtDlp(preset))
        assertEquals(provider.selector, DownloadFormatSelector.forYtDlp(provider))
    }
}

    @Test
    fun compatibleFallbackKeepsSelectedVideoHeightWithoutReusingItag() {
        val job = Job(url = "https://www.youtube.com/watch?v=example", title = "Test", uploader = "",
            thumbnail = null, kind = Kind.VIDEO, qualityLabel = "720p HD",
            selector = "137+bestaudio[ext=m4a]/137+bestaudio")
        assertEquals("bv*[height<=720]+ba/b[height<=720]/b", DownloadFormatSelector.compatibleFallback(job))
    }

    @Test
    fun compatibleFallbackUsesBestAvailableWhenHeightIsUnknown() {
        val job = Job(url = "https://www.youtube.com/watch?v=example", title = "Test", uploader = "",
            thumbnail = null, kind = Kind.VIDEO, qualityLabel = "Best available", selector = "248+bestaudio")
        assertEquals("bv*+ba/b", DownloadFormatSelector.compatibleFallback(job))
    }

    @Test
    fun compatibleAudioFallbackDoesNotReuseStaleAudioItag() {
        val job = Job(url = "https://www.youtube.com/watch?v=example", title = "Test", uploader = "",
            thumbnail = null, kind = Kind.AUDIO, qualityLabel = "128k", selector = "140")
        assertEquals("ba/b", DownloadFormatSelector.compatibleFallback(job))
    }

    @Test
    fun requestedFormatErrorIsClassifiedSeparatelyFromTransportFailure() {
        assertTrue(AttemptPolicy.formatUnavailable("ERROR: Requested format is not available. Use --list-formats"))
        assertTrue(AttemptPolicy.formatUnavailable("requested format not available"))
        assertFalse(AttemptPolicy.formatUnavailable("HTTP Error 403: Forbidden"))
    }
}
