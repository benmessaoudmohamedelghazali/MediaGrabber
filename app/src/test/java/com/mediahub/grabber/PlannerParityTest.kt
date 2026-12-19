package com.mediahub.grabber

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * PR 2: Planner parity test — validates the Kotlin fallback planner against
 * shared golden fixtures. The Rust planner tests the same fixtures via cargo test.
 *
 * Both planners must produce equivalent selectors and key argument patterns.
 */
@RunWith(Parameterized::class)
class PlannerParityTest(
    private val fixtureName: String,
    private val fixtureJson: String
) {

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun fixtures(): Collection<Array<Any>> {
            val dir = java.io.File("app/src/test/resources/planner-fixtures")
            return dir.listFiles { f -> f.extension == "json" }?.map { f ->
                arrayOf(f.nameWithoutExtension as Any, f.readText() as Any)
            } ?: emptyList()
        }
    }

    @Test
    fun `kotlin fallback matches golden fixture`() {
        val fixture = JSONObject(fixtureJson)
        val input = fixture.getJSONObject("input")
        val expected = fixture.getJSONObject("expected")

        val kind = if (input.optString("kind") == "audio") Kind.AUDIO else Kind.VIDEO
        val plan = Native.buildPlan(
            kind = kind,
            formatId = input.optString("format_id", ""),
            height = input.optInt("height", 0),
            progressive = input.optBoolean("progressive", false),
            playlist = input.optBoolean("playlist", false),
            audioFormat = input.optString("audio_format", "").ifEmpty { null },
            ffmpeg = input.optBoolean("ffmpeg", false),
            aria2 = input.optBoolean("aria2", false),
            jsRuntime = input.optString("js_runtime", ""),
            frags = input.optInt("concurrent_fragments", 32),
            parallel = input.optInt("parallel", 1),
            selectorOverride = input.optString("selector_override", ""),
            aria2Path = input.optString("aria2_path", ""),
            concurrentDownloads = input.optInt("concurrent_downloads", 0),
            limitRate = input.optLong("limit_rate", 0),
            avoidThrottling = input.optBoolean("avoid_throttling", true)
        )

        // Verify plan version
        assertEquals("Plan version must be current", Native.PLAN_VERSION, plan.planVersion)

        // Verify selector
        val expectedSelector = expected.optString("selector", "")
        if (expectedSelector.isNotEmpty()) {
            assertEquals("Selector mismatch for $fixtureName", expectedSelector, plan.selector)
        }
        val selectorContains = expected.optString("selector_contains", "")
        if (selectorContains.isNotEmpty()) {
            assertTrue("Selector should contain '$selectorContains' for $fixtureName, got: ${plan.selector}",
                plan.selector.contains(selectorContains))
        }

        // Verify merge
        assertEquals("Merge flag mismatch for $fixtureName",
            expected.optBoolean("merge", false), plan.merge)

        // Verify downloader args presence
        if (expected.optBoolean("has_downloader_args", false)) {
            val hasDownloader = plan.args.any { it.first == "--downloader" }
            assertTrue("Expected --downloader arg for $fixtureName", hasDownloader)
        }

        // Verify max-downloads
        if (expected.optBoolean("has_max_downloads", false)) {
            val hasMaxDl = plan.args.any { it.first == "--max-downloads" }
            assertTrue("Expected --max-downloads for $fixtureName", hasMaxDl)
        }

        // Verify audio format mp3
        if (expected.optBoolean("has_audio_format_mp3", false)) {
            val hasMp3 = plan.args.any { it.first == "--audio-format" && it.second == "mp3" }
            assertTrue("Expected --audio-format mp3 for $fixtureName", hasMp3)
        }

        // Verify rate limit
        if (expected.optBoolean("has_limit_rate", false)) {
            val hasLimit = plan.args.any { it.first == "--limit-rate" }
            assertTrue("Expected --limit-rate for $fixtureName", hasLimit)
        }

        // Verify yes-playlist
        if (expected.optBoolean("has_yes_playlist", false)) {
            val hasYesPl = plan.args.any { it.first == "--yes-playlist" }
            assertTrue("Expected --yes-playlist for $fixtureName", hasYesPl)
        }

        // Verify aria connections when parallel > 1
        val expectedAriaConn = expected.optInt("aria_connections", 0)
        if (expectedAriaConn > 0) {
            val dlArgs = plan.args.find { it.first == "--downloader-args" }?.second ?: ""
            assertTrue("Expected aria -x $expectedAriaConn in downloader-args for $fixtureName",
                dlArgs.contains("-x $expectedAriaConn"))
        }

        // Native should be false (we're testing Kotlin fallback)
        assertFalse("Kotlin fallback must report native=false", plan.native)
    }

    @Test
    fun `plan version matches between kotlin and fixture contract`() {
        assertEquals("PLAN_VERSION constant must be 1 (matches Rust)", 1, Native.PLAN_VERSION)
    }
}
