package com.mediahub.grabber

import org.junit.Assert.*
import org.junit.Test

/** Alpha 8 (vc 93): honest presets/labels and clean YouTube download arguments. */
class AlphaEightPolicyTest {

    @Test
    fun youtube_urls_use_pinned_client_args_and_social_urls_do_not() {
        val urls = listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://youtu.be/dQw4w9WgXcQ",
            "https://m.youtube.com/shorts/dQw4w9WgXcQ",
            "https://www.youtube.com/playlist?list=PL1234567890abcd"
        )
        for (u in urls) {
            assertTrue("expected YouTube for $u", ExtractionPolicy.isYouTubeUrl(u))
            assertEquals(ExtractionPolicy.YOUTUBE_EXTRACTOR_ARGS, ExtractionPolicy.youtubeExtractorArgs(u))
        }
        assertTrue(ExtractionPolicy.YOUTUBE_EXTRACTOR_ARGS.contains("visionos"))
        assertFalse(ExtractionPolicy.YOUTUBE_EXTRACTOR_ARGS.contains("android_vr"))
        for (u in listOf("https://www.instagram.com/reel/abc/", "https://vimeo.com/12345", "https://evil.example/?u=youtube.com")) {
            assertFalse(ExtractionPolicy.isYouTubeUrl(u))
            assertNull(ExtractionPolicy.youtubeExtractorArgs(u))
        }
    }

    @Test
    fun clean_download_args_drop_max_downloads_format_and_duplicate_extractor_args() {
        val raw = listOf(
            "--retries" to "10",
            "--max-downloads" to "2",
            "--downloader" to "/native/libaria2c.so",
            "--extractor-args" to "youtube:player_client=web",
            "-f" to "18",
            "--no-overwrites" to ""
        )
        val cleaned = ExtractionPolicy.cleanDownloadArgs(raw, youtube = true)
        assertTrue(cleaned.none { it.first == "--max-downloads" })
        assertTrue(cleaned.none { it.first == "-f" })
        assertTrue(cleaned.none { it.first == "--extractor-args" })
        assertTrue("--retries" to "10" in cleaned)
        assertTrue("--downloader" to "/native/libaria2c.so" in cleaned)
        assertTrue("--no-overwrites" to "" in cleaned)

        val nonYt = ExtractionPolicy.cleanDownloadArgs(
            listOf("--max-downloads" to "4", "--extractor-args" to "tiktok:app_id=1"), youtube = false
        )
        assertEquals(listOf("--extractor-args" to "tiktok:app_id=1"), nonYt)
    }

    @Test
    fun format_selector_keeps_job_selector_verbatim_and_fallback_prefers_h264() {
        val info = Ytdlp.quickInfo("https://www.youtube.com/watch?v=Lo4ZHnfsuEI")
        for (r in info.videos + info.audios) {
            assertEquals(r.formatId, ExtractionPolicy.formatSelector(r.kind, r.formatId, r.label, compatibleFallback = false))
        }
        val fb1080 = ExtractionPolicy.formatSelector(Kind.VIDEO, "299+bestaudio", "1080p  HD", compatibleFallback = true)
        assertTrue(fb1080.contains("bv*[vcodec^=avc1][height<=1080]"))
        assertTrue(fb1080.startsWith("bv*[vcodec^=avc1][height<=1080]+ba[ext=m4a]"))
        assertFalse("fallback must never prefer bare uncapped bv*+ba (AV1): $fb1080", fb1080.contains("bv*+ba"))
        assertEquals("299+bestaudio[ext=m4a]/299+bestaudio",
            ExtractionPolicy.formatSelector(Kind.VIDEO, "299", "1080p", compatibleFallback = false))
        assertEquals("140/ba[ext=m4a]/ba/b",
            ExtractionPolicy.formatSelector(Kind.AUDIO, "140", "129k", compatibleFallback = false))
        val fbAudio = ExtractionPolicy.formatSelector(Kind.AUDIO, "140", "129k", compatibleFallback = true)
        assertEquals("ba[ext=m4a]/ba/b", fbAudio)
    }

    @Test
    fun youtube_presets_resolve_exact_heights_and_honest_360p() {
        val info = Ytdlp.quickInfo("https://www.youtube.com/watch?v=Lo4ZHnfsuEI")
        assertTrue(info.videos.all { it.isPreset })
        assertTrue(info.audios.all { it.isPreset })
        assertTrue(info.videos.all { it.sub.contains("video+audio") })
        val byLabel = info.videos.associateBy { it.label }
        for ((label, h) in listOf("1080p" to 1080, "720p" to 720, "480p" to 480)) {
            val r = byLabel.getValue(label)
            assertEquals(h, r.height)
            assertTrue("1080/720/480 presets must lead with H.264 video-only merge: ${r.formatId}",
                r.formatId.startsWith("bv*[vcodec^=avc1][height<=$h]"))
            assertTrue(r.formatId.contains("ba[ext=m4a]"))
        }
        val p360 = byLabel.getValue("360p")
        assertEquals(360, p360.height)
        assertTrue(p360.progressive)
        assertTrue("360p preset uses progressive itag 18", p360.formatId.startsWith("18/"))
        assertNull(info.audios.first().audioFormat)
        assertEquals("mp3", info.audios.last().audioFormat)
    }

    @Test
    fun media_info_labels_progressive_versus_video_only_accurately() {
        val json = """{"title":"Test","uploader":"U","duration":60,"formats":[
            {"format_id":"18","url":"https://cdn.example/18.mp4","height":360,"fps":30,
             "vcodec":"avc1.42001E","acodec":"mp4a.40.2","ext":"mp4","tbr":600},
            {"format_id":"137","url":"https://cdn.example/137.mp4","height":1080,"fps":30,
             "vcodec":"avc1.640028","acodec":"none","ext":"mp4","tbr":2000},
            {"format_id":"sb0","height":180,"vcodec":"none","acodec":"none","ext":"mhtml"}
        ]}"""
        val info = MediaInfo.parse(json)
        val r18 = info.videos.firstOrNull { it.formatId == "18" } ?: error("missing 18: ${info.videos}")
        val r137 = info.videos.firstOrNull { it.formatId == "137" } ?: error("missing 137: ${info.videos}")
        assertTrue(r18.progressive)
        assertTrue(r18.sub.contains("video+audio"))
        assertFalse(r137.progressive)
        assertTrue(r137.sub.endsWith("video only"))
        assertFalse(r137.sub.contains("merged"))
        assertTrue(info.videos.none { it.formatId.startsWith("sb") })
        assertTrue(info.audios.isEmpty())
    }

    @Test
    fun synth_from_top_level_respects_acodec() {
        val videoOnly = MediaInfo.parse(
            """{"title":"Solo","duration":10,"url":"https://cdn.example/v.mp4","format_id":"v1",
                "vcodec":"avc1.42","acodec":"none","height":720,"ext":"mp4","tbr":1000}"""
        ).videos.single()
        assertFalse(videoOnly.progressive)
        assertTrue(videoOnly.sub.contains("video only"))

        val prog = MediaInfo.parse(
            """{"title":"Solo2","duration":10,"url":"https://cdn.example/p.mp4","format_id":"18",
                "vcodec":"avc1.42","acodec":"mp4a.40.2","height":360,"ext":"mp4","tbr":600}"""
        ).videos.single()
        assertTrue(prog.progressive)
        assertTrue(prog.sub.contains("video+audio"))
    }

    @Test
    fun direct_processes_passes_configured_environment_only_when_set() {
        val p = DirectProcesses()
        assertTrue(p.environment.isEmpty())
        p.environment = mapOf("MG_ALPHA8_ENV" to "alpha8-env-ok")
        p.begin("envtest")
        try {
            val lines = java.util.concurrent.CopyOnWriteArrayList<String>()
            val code = p.run("envtest", listOf("/bin/sh", "-c", "printenv MG_ALPHA8_ENV"), { true }) { lines.add(it) }
            assertEquals(0, code)
            assertEquals("alpha8-env-ok", lines.joinToString(""))
        } finally {
            p.close()
        }
    }
}
