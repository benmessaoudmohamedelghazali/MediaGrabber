package com.mediahub.grabber

import com.mediahub.grabber.engine.DirectStreamCache
import com.mediahub.grabber.engine.PoTokenScript
import com.mediahub.grabber.engine.YouTubeFastResolver
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Alpha 9 (vc 94): pure fast YouTube resolver, selector coverage, snapshot handoff and PoToken helpers. */
class AlphaNinePolicyTest {
    private val videoUrl = "https://www.youtube.com/watch?v=Lo4ZHnfsuEI"

    @Before fun setUp() { DirectStreamCache.clear() }
    @After fun tearDown() { DirectStreamCache.clear() }

    private fun fmt(
        itag: Int,
        mime: String,
        height: Int = 0,
        fps: Int = 0,
        url: String? = "https://rr1---sn-test.googlevideo.com/videoplayback?itag=$itag&expire=1800000000&sig=abc",
        bitrate: Long = 2_500_000L,
        length: String? = "26582867",
        signatureCipherOnly: Boolean = false
    ): JSONObject = JSONObject().apply {
        put("itag", itag)
        put("mimeType", mime)
        if (height > 0) put("height", height)
        if (fps > 0) put("fps", fps)
        put("bitrate", bitrate)
        put("averageBitrate", bitrate)
        if (length != null) put("contentLength", length)
        if (signatureCipherOnly) {
            put("signatureCipher", "s=ABCDEFG&sp=sig&url=https%3A%2F%2Frr1---sn-test.googlevideo.com%2Fvideoplayback")
        } else if (url != null) {
            put("url", url)
        }
    }

    /** Realistic VISIONOS-shaped response: no muxed 18 by default, duplicated audio itags, avc1 mp4 adaptive + av01. */
    private fun visionOsJson(includeMuxed18: Boolean = false): String {
        val adaptive = JSONArray().apply {
            put(fmt(299, "video/mp4; codecs=\"avc1.64002A\"", height = 1080, fps = 60, bitrate = 3_813_000L, length = "359430828"))
            put(fmt(298, "video/mp4; codecs=\"avc1.4D4020\"", height = 720, fps = 60, bitrate = 2_160_000L, length = "203602256"))
            put(fmt(135, "video/mp4; codecs=\"avc1.4D401F\"", height = 480, fps = 30, bitrate = 466_000L, length = "43963298"))
            put(fmt(134, "video/mp4; codecs=\"avc1.4D401E\"", height = 360, fps = 30, bitrate = 282_000L, length = "26582867"))
            put(fmt(401, "video/mp4; codecs=\"av01.0.13M.08\"", height = 2160, fps = 60, bitrate = 9_007_000L, length = "848992664"))
            // WebM vp9 adaptive — direct mux path must decline non-mp4 containers.
            put(fmt(247, "video/webm; codecs=\"vp9\"", height = 720, fps = 30, bitrate = 1_400_000L, length = "120000000"))
            // signatureCipher-only and blank url entries MUST be skipped (never downloaded blind).
            put(fmt(137, "video/mp4; codecs=\"avc1.640028\"", height = 1080, fps = 30, url = null, signatureCipherOnly = true))
            put(fmt(313, "video/mp4; codecs=\"vp9\"", height = 2160, url = "   "))
            // Audio — 140 m4a preferred, duplicated in real VISIONOS payloads.
            put(fmt(139, "audio/mp4; codecs=\"mp4a.40.5\"", bitrate = 48_800L, length = "4599644"))
            put(fmt(140, "audio/mp4; codecs=\"mp4a.40.2\"", bitrate = 129_500L, length = "12204934"))
            put(fmt(251, "audio/webm; codecs=\"opus\"", bitrate = 130_400L, length = "12290934"))
            // Duplicate 140 with a different URL -> dedupe keeping first deterministically.
            put(fmt(140, "audio/mp4; codecs=\"mp4a.40.2\"", bitrate = 128_000L, length = "12111111",
                url = "https://rr1---sn-test.googlevideo.com/videoplayback?itag=140dup&expire=1800000000"))
        }
        val root = JSONObject().apply {
            put("playabilityStatus", JSONObject().put("status", "OK"))
            put("videoDetails", JSONObject().apply {
                put("title", "Music Track 4K60 HDR")
                put("author", "Test Channel")
                put("lengthSeconds", "754")
                put("isLiveContent", false)
                put("thumbnail", JSONObject().put("thumbnails", JSONArray().put(JSONObject()
                    .put("url", "https://i.ytimg.com/vi/Lo4ZHnfsuEI/hqdefault.jpg"))))
            })
            put("streamingData", JSONObject().apply {
                put("adaptiveFormats", adaptive)
                // Decoy manifests must never be used as direct URLs
                put("hlsManifestUrl", "https://manifest.googlevideo.com/api/manifest/hls_variant/playlist.m3u8")
                put("serverAbrStreamingUrl", "https://rr1---sn-test.googlevideo.com/sabr/Lo4ZHnfsuEI")
                if (includeMuxed18) {
                    put("formats", JSONArray().put(
                        fmt(18, "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"", height = 360, fps = 30,
                            bitrate = 550_000L, length = null,
                            url = "https://rr1---sn-test.googlevideo.com/videoplayback?itag=18&mime=video%2Fmp4&expire=1800000000&sig=mux")
                    ))
                }
            })
        }
        return root.toString()
    }

    @Test fun parse_player_yields_honest_rows_preferred_candidates_and_sizes() {
        val p = JSONObject(visionOsJson(includeMuxed18 = true))
        val parsed = YouTubeFastResolver().parsePlayer(p, "Lo4ZHnfsuEI", "visionos-UA", "VISIONOS")!!
        assertEquals("Music Track 4K60 HDR", parsed.info.title)
        assertEquals(754, parsed.info.durationSec)
        assertTrue(parsed.info.hasFormats)
        assertFalse(parsed.info.isCollection)

        // Progressive itag 18 ONLY from formats
        val r18 = parsed.info.videos.first { it.formatId == "18" }
        assertTrue(r18.progressive)
        assertTrue(r18.sub.contains("video+audio"))
        assertFalse(r18.sub.contains("merged"))
        val c18 = parsed.candidates.first { it.kind == Kind.VIDEO && it.formatId == "18" }
        assertTrue(c18.progressive)
        assertNull(c18.audioUrl)
        assertTrue(c18.videoUrl.contains("itag=18"))

        // Non-progressive adaptive rows: video only, NOT merged, muxable mp4 + m4a 140 candidate
        val vids = parsed.info.videos.filter { !it.progressive }
        assertTrue(vids.isNotEmpty())
        for (row in vids) {
            assertFalse(row.sub.contains("merged"))
            assertTrue(row.sub.contains("video only"))
        }
        val c299 = parsed.candidates.first { it.kind == Kind.VIDEO && it.formatId == "299" }!!
        assertFalse(c299.progressive)
        assertEquals("mp4", c299.ext)
        assertEquals("m4a", c299.audioExt)
        assertEquals("140", c299.audioFormatId)
        assertTrue(c299.audioUrl!!.contains("itag=140"))
        assertFalse(c299.audioUrl!!.contains("itag=140dup"))
        assertEquals(359_430_828L, rSize(parsed.info, "299"))

        // Webm vp9 and signatureCipher-only and blank urls are never direct candidates
        assertFalse(parsed.candidates.any { it.formatId == "247" })
        assertFalse(parsed.candidates.any { it.formatId == "137" })
        assertFalse(parsed.candidates.any { it.formatId == "313" })
        assertTrue(parsed.candidates.all { it.ext == "mp4" || it.kind == Kind.AUDIO })

        // 140 candidate URL is the first occurrence (deduped deterministically), only one 140 AUDIO candidate
        val a140s = parsed.candidates.filter { it.kind == Kind.AUDIO && it.formatId == "140" }
        assertEquals(1, a140s.size)
        assertFalse(a140s.first().videoUrl.contains("itag=140dup"))

        // Audio candidates contract (task item 6)
        for (a in parsed.candidates.filter { it.kind == Kind.AUDIO }) {
            assertTrue(a.progressive)
            assertNull(a.audioUrl)
            assertTrue(a.ext == "m4a" || a.ext == "webm")
            assertTrue(a.videoUrl.startsWith("https://"))
        }

        // Exact size from contentLength vs estimated filesize_approx when contentLength absent (18 has no contentLength)
        assertFalse(rEstimated(parsed.info, "299"))
        assertTrue(rEstimated(parsed.info, "18"))
        assertTrue(rSize(parsed.info, "18") > 0L)

        // Snapshot -> ExtractionSnapshots -> compact MediaInfo roundtrip (offline, fresh store)
        var now = 1_799_000_000_000L
        val store = ExtractionSnapshotStore { now }
        assertTrue(store.put(videoUrl, parsed.snapshotJson, "2026.12.12", collection = false))
        assertNotNull(store.get(videoUrl, "2026.12.12"))
        assertNull(store.get(videoUrl, "other-engine"))
        val compact = ExtractionSnapshots.compactForCache(parsed.snapshotJson)
        assertTrue(MediaInfo.parseCompact(compact).hasFormats)
    }

    private fun rSize(info: MediaInfo, id: String): Long =
        (info.videos + info.audios).first { it.formatId == id }.size

    private fun rEstimated(info: MediaInfo, id: String): Boolean =
        (info.videos + info.audios).first { it.formatId == id }.estimated

    @Test fun parse_player_declines_live_non_ok_and_manifest_only_responses() {
        val p = JSONObject(visionOsJson())
        p.getJSONObject("videoDetails").put("isLiveContent", true)
        assertNull(YouTubeFastResolver().parsePlayer(p, "Lo4ZHnfsuEI", "ua"))

        val login = JSONObject(visionOsJson())
        login.getJSONObject("playabilityStatus").put("status", "LOGIN_REQUIRED")
        assertNull(YouTubeFastResolver().parsePlayer(login, "Lo4ZHnfsuEI", "ua"))

        // Only hlsManifestUrl/serverAbrStreamingUrl — never turn them into progressive direct rows
        val hlsOnly = JSONObject().apply {
            put("playabilityStatus", JSONObject().put("status", "OK"))
            put("videoDetails", JSONObject().put("title", "Live").put("isLiveContent", false))
            put("streamingData", JSONObject()
                .put("hlsManifestUrl", "https://manifest.googlevideo.com/hls.m3u8")
                .put("serverAbrStreamingUrl", "https://rr.googlevideo.com/sabr"))
        }
        assertNull(YouTubeFastResolver().parsePlayer(hlsOnly, "Lo4ZHnfsuEI", "ua"))
    }

    @Test fun resolve_happy_path_uses_visionos_and_visitordata_without_pot_and_stores_direct() {
        val reqs = mutableListOf<YouTubeFastResolver.HttpRequest>()
        val vidData = "CgtIZm9vYmFyYmF6MTIzNDU2Nzg5MA=="
        val fetcher: (YouTubeFastResolver.HttpRequest) -> YouTubeFastResolver.HttpResponse = { r ->
            reqs.add(r)
            when {
                r.url == YouTubeFastResolver.VISITOR_URL ->
                    YouTubeFastResolver.HttpResponse(200, """{"responseContext":{"visitorData":"$vidData"}}""")
                r.url == YouTubeFastResolver.PLAYER_URL && r.body.contains("\"clientName\":\"VISIONOS\"") ->
                    YouTubeFastResolver.HttpResponse(200, visionOsJson())
                else -> YouTubeFastResolver.HttpResponse(403, "{}")
            }
        }
        var potCalls = 0
        val r = YouTubeFastResolver(fetcher = fetcher, clock = { 1_799_000_000_000L })
            .resolve(
                url = videoUrl, timeoutMs = 6_000L,
                potProvider = { potCalls++; "shoudl-not-be-called-token-123456" }
            )
        assertNotNull(r)
        assertEquals("VISIONOS", r!!.clientName)
        assertEquals(0, potCalls)
        // Visitor called once and sent in body + header
        assertEquals(1, reqs.count { it.url == YouTubeFastResolver.VISITOR_URL })
        val playerReq = reqs.first { it.url == YouTubeFastResolver.PLAYER_URL }
        assertEquals(vidData, playerReq.headers["X-Goog-Visitor-Id"])
        assertTrue(JSONObject(playerReq.body).getJSONObject("context").getJSONObject("client").getString("visitorData") == vidData)
        // No cookies or authorization ever sent
        assertTrue(playerReq.headers.keys.none { it.equals("Cookie", true) || it.equals("Authorization", true) })
        // DirectStreamCache populated automatically
        assertNotNull(DirectStreamCache.find(videoUrl, "299", Kind.VIDEO, 0))
        assertNotNull(YouTubeFastResolver().parsePlayer(JSONObject(visionOsJson()), "x", "ua"))
    }

    @Test fun resolve_visitors_ttl_fallback_to_android_and_bot_gate_rescue() {
        var now = 1_800_000_000_000L
        val reqs = mutableListOf<YouTubeFastResolver.HttpRequest>()
        var botGateMode = false
        val fetcher: (YouTubeFastResolver.HttpRequest) -> YouTubeFastResolver.HttpResponse = { r ->
            reqs.add(r)
            val client = JSONObject(r.body).getJSONObject("context").getJSONObject("client")
            val cn = client.optString("clientName")
            when {
                r.url == YouTubeFastResolver.VISITOR_URL ->
                    YouTubeFastResolver.HttpResponse(200, """{"responseContext":{"visitorData":"vd-$now"}}""")
                botGateMode -> {
                    val hasPot = JSONObject(r.body).optJSONObject("serviceIntegrityDimensions")?.optString("poToken")
                    if (!hasPot.isNullOrBlank()) YouTubeFastResolver.HttpResponse(200, visionOsJson())
                    else YouTubeFastResolver.HttpResponse(200,
                        """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}""")
                }
                cn == "VISIONOS" -> YouTubeFastResolver.HttpResponse(200,
                    """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"VisionOS client temporarily unavailable"}}""")
                cn == "ANDROID" -> YouTubeFastResolver.HttpResponse(200, androidWithProgressive18())
                else -> YouTubeFastResolver.HttpResponse(500, "{}")
            }
        }
        val solver = YouTubeFastResolver(fetcher = fetcher, clock = { now })
        var potCalls = 0
        val r1 = solver.resolve("https://www.youtube.com/watch?v=aaaaaaaaaaa", timeoutMs = 8_000L,
            potProvider = { potCalls++; "validtoken123456789012345" })
        assertNotNull(r1)
        assertEquals("ANDROID", r1!!.clientName)
        assertEquals(0, potCalls) // VISIONOS non-bot failure + ANDROID success never mints pot
        assertTrue(reqs.any { it.headers["X-YouTube-Client-Name"] == "3" })
        val androidBody = JSONObject(reqs.last { it.headers["X-YouTube-Client-Name"] == "3" }.body)
        assertEquals(30, androidBody.getJSONObject("context").getJSONObject("client").getInt("androidSdkVersion"))

        // Fresh visitorData reuse inside TTL across another URL, then refresh after TTL
        reqs.clear()
        solver.resolve("https://www.youtube.com/watch?v=bbbbbbbbbbb", timeoutMs = 8_000L)
        assertEquals(0, reqs.count { it.url == YouTubeFastResolver.VISITOR_URL })
        now += YouTubeFastResolver.VISITOR_TTL_MS + 5_000L
        solver.resolve("https://www.youtube.com/watch?v=ccccccccccc", timeoutMs = 8_000L)
        assertEquals(1, reqs.count { it.url == YouTubeFastResolver.VISITOR_URL })

        // Bot-gate on all clients -> potProvider invoked once and passed in serviceIntegrityDimensions.poToken
        botGateMode = true
        now += 100_000L
        reqs.clear()
        val rBot = solver.resolve("https://www.youtube.com/watch?v=ddddddddddd", timeoutMs = 16_000L,
            potProvider = { potCalls++; "minted_pot_token_abcdefgh12345678" })
        assertNotNull(rBot)
        assertTrue("pot should be minted on bot gate", potCalls >= 1)
        assertTrue(reqs.any { req ->
            req.url == YouTubeFastResolver.PLAYER_URL &&
                req.body.contains("minted_pot_token_abcdefgh12345678")
        })

        // Cancelled upfront or non-YouTube or playlist-only -> no network at all
        reqs.clear()
        assertNull(solver.resolve(videoUrl, timeoutMs = 5_000L, cancelled = { true }, potProvider = { potCalls++; "x".repeat(32) }))
        assertNull(solver.resolve("https://www.instagram.com/reel/abc/", timeoutMs = 5_000L))
        assertNull(solver.resolve("https://www.youtube.com/playlist?list=PL1234567890abcd", timeoutMs = 5_000L))
        assertEquals(0, reqs.size)
    }

    @Test fun resolve_respects_budget_with_advancing_fake_clock() {
        var now = 10_000L
        val fetcher: (YouTubeFastResolver.HttpRequest) -> YouTubeFastResolver.HttpResponse = {
            now += 25_000L // simulate each HTTP taking 25 seconds while budget is 4s
            YouTubeFastResolver.HttpResponse(200, """{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}""")
        }
        val s = YouTubeFastResolver(fetcher = fetcher, clock = { now })
        assertNull(s.resolve(videoUrl, timeoutMs = 4_000L))
    }

    private fun androidWithProgressive18(): String {
        val adaptive = JSONArray().apply {
            put(fmt(137, "video/mp4; codecs=\"avc1.640028\"", height = 1080, fps = 30,
                url = "https://rr.android.googlevideo.com/videoplayback?itag=137&expire=1800000000"))
            put(fmt(140, "audio/mp4; codecs=\"mp4a.40.2\"", bitrate = 128_000L, length = "3449447"))
        }
        val mux = JSONArray().put(
            fmt(18, "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"", height = 360, fps = 25, bitrate = 500_000L, length = null)
        )
        return JSONObject().apply {
            put("playabilityStatus", JSONObject().put("status", "OK"))
            put("videoDetails", JSONObject().put("title", "Android progressive video").put("author", "YT")
                .put("lengthSeconds", "213").put("isLiveContent", false))
            put("streamingData", JSONObject().put("adaptiveFormats", adaptive).put("formats", mux))
        }.toString()
    }

    @Test fun merge_progressive_adds_android_itag_18_without_overriding_visionos_urls() {
        val solver = YouTubeFastResolver()
        val base = solver.parsePlayer(JSONObject(visionOsJson()), "Lo4ZHnfsuEI", "vis-ua", "VISIONOS")!!
        val android = JSONObject(androidWithProgressive18())
        val merged = solver.mergeProgressive(base, android, "android-ua")
        val c18 = merged.candidates.firstOrNull { it.kind == Kind.VIDEO && it.formatId == "18" }
        assertNotNull(c18)
        assertTrue(c18!!.progressive)
        assertNull(c18.audioUrl)
        // Existing VISIONOS 299 URL unchanged (not replaced with ANDROID URL)
        val c299 = merged.candidates.first { it.kind == Kind.VIDEO && it.formatId == "299" }
        assertFalse(c299.videoUrl.contains("rr.android.googlevideo.com"))
        assertTrue(merged.info.videos.any { it.formatId == "18" && it.progressive })
    }

    private fun seedRealisticStore(): List<DirectStreamCache.StreamCandidate> {
        val parsed = YouTubeFastResolver().parsePlayer(JSONObject(visionOsJson(includeMuxed18 = true)), "Lo4ZHnfsuEI", "ua")!!
        DirectStreamCache.put(videoUrl, parsed.info.title, parsed.candidates)
        return parsed.candidates
    }

    @Test fun select_handles_native_plan_and_preset_job_selectors_and_mp3_and_declines_unsupported() {
        seedRealisticStore()

        // Native.buildPlan selectors via Enqueuer.buildJob
        val row299 = FormatRow(Kind.VIDEO, "299", "1080p", "avc1 · mp4 · video only", 359_430_828L, 1080, 60, false, 3800)
        val job299 = Enqueuer.buildJob(videoUrl, "t", "u", Kind.VIDEO, row299, "1080p", preset = false)
        val c299 = DirectStreamCache.select(job299.url, job299.selector, job299.kind)
        assertNotNull("expected select for ${job299.selector}", c299)
        assertEquals("299", c299!!.formatId)
        assertTrue(c299.audioUrl != null && c299.ext == "mp4" && c299.audioExt == "m4a")

        val row18 = FormatRow(Kind.VIDEO, "18", "360p", "avc1 · video+audio", 22_000_000L, 360, 30, true, 550)
        val job18 = Enqueuer.buildJob(videoUrl, "t", "u", Kind.VIDEO, row18, "360p", preset = false)
        val c18 = DirectStreamCache.select(job18.url, job18.selector, job18.kind)
        assertNotNull(c18)
        assertEquals("18", c18!!.formatId)
        assertTrue(c18.progressive && c18.audioUrl == null)

        // AUDIO numeric job selectors (Native.buildPlan "{id}/bestaudio") + formatSelector chain ("140/ba[ext=m4a]/ba/b")
        val audioSelectors = listOf("140", "140/bestaudio", "140/ba[ext=m4a]/ba/b", "ba[ext=m4a]/ba/b", "ba/b")
        for (sel in audioSelectors) {
            val ac = DirectStreamCache.select(videoUrl, sel, Kind.AUDIO)
            assertNotNull("audio select missing for $sel", ac)
            assertEquals(Kind.AUDIO, ac!!.kind)
            assertTrue(ac.progressive)
            assertNull(ac.audioUrl)
            assertTrue(ac.ext in setOf("m4a", "webm"))
        }
        // MP3 preset from AUDIO_PRESETS / AudioOptions ("ba/b" with audioFormat="mp3")
        val presetMp3Row = FormatRow(Kind.AUDIO, "ba/b", "MP3", "converted after download", 0, 0, 0, false, 90, audioFormat = "mp3")
        val jobMp3 = Enqueuer.buildJob(videoUrl, "t", "u", Kind.AUDIO, presetMp3Row, "MP3", preset = true)
        assertEquals("mp3", jobMp3.audioFormat)
        val mp3Src = DirectStreamCache.select(jobMp3.url, jobMp3.selector, jobMp3.kind)
        assertNotNull(mp3Src)
        assertEquals("m4a", mp3Src!!.ext) // m4a source -> ffmpeg libmp3lame in tryDirectAria2

        // Video presets from YT_VIDEO_PRESETS (preset = true keeps selector verbatim)
        for (sel in listOf(
            ExtractionPolicy.BEST_H264_SELECTOR,
            ExtractionPolicy.h264MergeChain(1080),
            ExtractionPolicy.h264MergeChain(720),
            ExtractionPolicy.h264MergeChain(480),
            "18/b[height<=360]/b"
        )) {
            val presetRow = FormatRow(Kind.VIDEO, sel, "preset", "H.264", 0, 1080, 0, true, 50)
            val pj = Enqueuer.buildJob(videoUrl, "t", "u", Kind.VIDEO, presetRow, "preset", preset = true)
            assertEquals(sel, pj.selector)
            val vc = DirectStreamCache.select(pj.url, pj.selector, pj.kind)
            assertNotNull("preset selector should be supported by direct: $sel", vc)
            assertEquals(Kind.VIDEO, vc!!.kind)
            assertEquals("mp4", vc.ext)
            assertTrue(vc.progressive || (vc.audioUrl != null && vc.audioExt == "m4a"))
        }
        assertEquals(720, DirectStreamCache.select(videoUrl, ExtractionPolicy.h264MergeChain(720), Kind.VIDEO)!!.height)
        assertTrue(DirectStreamCache.select(videoUrl, "18/b[height<=360]/b", Kind.VIDEO)!!.height <= 360)

        // Preset <id>/best and <id> for non-progressive should still require proper mux compatibility
        // Non-mp4 (webm) mux candidates must be declined cleanly so yt-dlp handles webm muxing.
        DirectStreamCache.put(videoUrl, "t", listOf(
            DirectStreamCache.StreamCandidate(
                "248", Kind.VIDEO, 1080, false,
                "https://cdn.example/v248", "https://cdn.example/a140", "webm"
            )
        ))
        assertNull(DirectStreamCache.select(videoUrl, "248+bestaudio[ext=m4a]/248+bestaudio", Kind.VIDEO))
        assertNull(DirectStreamCache.select(videoUrl, "248+140", Kind.VIDEO))
    }

    @Test fun pot_helpers_itag_18_safe_token_safety_and_script_shape() {
        // itag 18 never gets pot appended
        val u18 = "https://rr.googlevideo.com/videoplayback?itag=18&sig=keepme"
        assertEquals(u18, YouTubeFastResolver.withPot(u18, "token-1234567890"))
        assertEquals(u18, PoTokenScript.withPot(u18, "token-1234567890"))

        // Non-18 URLs keep raw signature params and encode pot cleanly (replacing stale pot)
        val u299 = "https://rr.googlevideo.com/videoplayback?itag=299&sig=a%2Bb%3D&lsparams=1,2&pot=old"
        val out = PoTokenScript.withPot(u299, "NewPot+123/==")
        val uri = java.net.URI(out)
        val q = uri.rawQuery
        assertTrue(q.contains("itag=299"))
        assertTrue(q.contains("sig=a%2Bb%3D"))
        assertTrue(q.contains("lsparams=1,2"))
        assertFalse(q.contains("pot=old"))
        assertEquals(1, q.split('&').count { it.startsWith("pot=") })
        assertTrue(q.contains("pot=NewPot%2B123%2F%3D%3D"))

        // Token validation (no CRLF, no whitespace, length-bounded)
        assertFalse(PoTokenScript.isValidToken(null))
        assertFalse(PoTokenScript.isValidToken(""))
        assertFalse(PoTokenScript.isValidToken("short"))
        assertFalse(PoTokenScript.isValidToken("a".repeat(16) + "\r\nCookie: x"))
        assertFalse(PoTokenScript.isValidToken("token with spaces 1234567890"))
        assertTrue(PoTokenScript.isValidToken("A".repeat(704)))

        // Mint JS uses dynamic window property scan (never hardcoded minified key), mws args, SDF:notready, binding escaped
        val trickyBinding = "vid\"with\\quotes\n"
        val js = PoTokenScript.buildMintJs("nonce123", trickyBinding, 123_456L)
        assertTrue(js.contains("Object.getOwnPropertyNames(window)"))
        assertTrue(js.contains("bevasrs"))
        assertTrue(js.contains(".wpc"))
        assertTrue(js.contains("minter.mws({c: binding, mc: false, me: false})"))
        assertTrue(js.contains("SDF:notready"))
        assertTrue(js.contains("setTimeout(pollWpc, 1000)"))
        assertTrue(js.contains("deadline = 123456"))
        assertFalse(js.contains("bevasrs.shutdown"))
        assertTrue(js.contains(JSONObject.quote(trickyBinding)))
        // Verify escaped binding round-trips cleanly as a JS literal string content
        assertFalse(js.contains(trickyBinding)) // literal newline & raw quotes escaped via JSONObject.quote
    }

    @Test fun stable_identity_is_url_independent() {
        val a = YouTubeFastResolver.stableIdentity("Lo4ZHnfsuEI", "299", "140")
        val b = YouTubeFastResolver.stableIdentity("Lo4ZHnfsuEI", "299", "140")
        assertEquals(a, b)
        assertEquals(64, a.length)
        assertTrue(a.all { it in '0'..'9' || it in 'a'..'f' })
        assertNotEquals(a, YouTubeFastResolver.stableIdentity("Lo4ZHnfsuEI", "134", "140"))
        assertNotEquals(a, YouTubeFastResolver.stableIdentity("Lo4ZHnfsuEI", "299", null))
        assertNotEquals(a, YouTubeFastResolver.stableIdentity("dQw4w9WgXcQ", "299", "140"))
    }
}
