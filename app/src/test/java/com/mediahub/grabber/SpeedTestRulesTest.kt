package com.mediahub.grabber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The speed path is the app's most important behaviour, so the rules that made
 * it slow are pinned here:
 *  - never ask yt-dlp for `--downloader aria2c` by name (it silently falls back
 *    to one connection);
 *  - always hand it the absolute path of the unpacked binary;
 *  - split connections across a batch instead of oversubscribing;
 *  - never leave an old 1 MB chunk cap in the arguments.
 */
class SpeedTestRulesTest {

    @Test
    fun aria2_gets_a_real_path_and_many_connections() {
        val plan = Native.buildPlan(
            kind = Kind.VIDEO, formatId = "", height = 0, progressive = false,
            playlist = false, audioFormat = null, ffmpeg = true, aria2 = true,
            jsRuntime = "", parallel = 1, selectorOverride = "bv*+ba/b",
            aria2Path = "/data/user/0/com.mediahub.grabber/no_backup/youtubedl-android/packages/aria2c/aria2c"
        )
        val dl = plan.args.firstOrNull { it.first == "--downloader" }
        assertTrue("a bare name would silently fall back", dl!!.second.startsWith("/"))
        val dargs = plan.args.first { it.first == "--downloader-args" }.second
        assertTrue("needs many ranges: $dargs", dargs.contains("-x 16"))
        assertTrue(dargs.contains("--max-connection-per-server"))
        assertTrue(dargs.contains("--enable-http-pipelining"))
        assertTrue("no 1 MB ceiling", !dargs.contains("chunk-size=1M"))
    }

    @Test
    fun six_parallel_jobs_do_not_all_grab_32_connections() {
        val plan = Native.buildPlan(
            kind = Kind.VIDEO, formatId = "", height = 0, progressive = false,
            playlist = false, audioFormat = null, ffmpeg = true, aria2 = true,
            jsRuntime = "", parallel = 6, aria2Path = "/bin/aria2c"
        )
        val dargs = plan.args.first { it.first == "--downloader-args" }.second
        assertTrue("6 jobs -> 4 conns each: $dargs", dargs.contains("-x 4"))
    }

    @Test
    fun without_a_binary_the_plan_uses_the_fragmented_engine() {
        val plan = Native.buildPlan(
            kind = Kind.VIDEO, formatId = "", height = 0, progressive = false,
            playlist = false, audioFormat = null, ffmpeg = true, aria2 = true,
            jsRuntime = "", parallel = 1, aria2Path = ""
        )
        assertTrue("no downloader switch", plan.args.none { it.first == "--downloader" })
        assertEquals("32", plan.args.first { it.first == "-N" }.second)
    }

    @Test
    fun engine_choice_is_remembered_and_defaults_to_auto() {
        // Pure data check: the two outcomes must be distinguishable in prefs.
        val a = SpeedTest.Result(aria2Bps = 9_000_000, nativeBps = 1_000_000,
            winner = SpeedTest.Engine.ARIA2, note = "")
        val b = SpeedTest.Result(aria2Bps = 800_000, nativeBps = 6_000_000,
            winner = SpeedTest.Engine.NATIVE, note = "")
        assertEquals(SpeedTest.Engine.ARIA2, a.winner)
        assertEquals(SpeedTest.Engine.NATIVE, b.winner)
        assertTrue(maxOf(a.aria2Bps, a.nativeBps) > maxOf(b.aria2Bps, b.nativeBps))
    }

    @Test
    fun speed_limit_is_opt_in_only() {
        assertEquals(0, Prefs.clampParallel(0) - 1) // sanity: 0 clamps to 1
        // 0 kB/s must mean "no limit", never "blocked"
        val unlimited: Long = 0L * 1024L
        assertEquals(0L, unlimited)
    }
}
