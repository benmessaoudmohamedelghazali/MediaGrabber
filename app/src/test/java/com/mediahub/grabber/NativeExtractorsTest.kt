package com.mediahub.grabber

import com.mediahub.grabber.engine.DirectStreamCache
import com.mediahub.grabber.engine.NativeYouTubeExtractor
import com.mediahub.grabber.engine.NativeYouTubePlaylist
import com.mediahub.grabber.engine.SocialExtractors
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class NativeExtractorsTest {

    @Before
    fun setUp() {
        DirectStreamCache.clear()
    }

    @Test
    fun youtube_player_json_parses_formats_and_populates_direct_cache() {
        val url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        val json = JSONObject("""
            {
              "playabilityStatus": {"status": "OK"},
              "videoDetails": {
                "videoId": "dQw4w9WgXcQ",
                "title": "Sample Video",
                "author": "Sample Channel",
                "lengthSeconds": "212",
                "isLiveContent": false
              },
              "streamingData": {
                "formats": [
                  {"itag": 18, "url": "https://cdn.example/18.mp4", "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"", "height": 360, "fps": 30, "bitrate": 500000, "contentLength": "1000000"}
                ],
                "adaptiveFormats": [
                  {"itag": 137, "url": "https://cdn.example/137.mp4", "mimeType": "video/mp4; codecs=\"avc1.640028\"", "height": 1080, "fps": 60, "bitrate": 4000000, "contentLength": "20000000"},
                  {"itag": 140, "url": "https://cdn.example/140.m4a", "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "contentLength": "3000000"}
                ]
              }
            }
        """.trimIndent())

        val info = NativeYouTubeExtractor.parsePlayerJson("dQw4w9WgXcQ", json, url, cookie = "SID=private")
        assertNotNull(info)
        assertEquals("Sample Video", info!!.title)
        assertEquals(212, info.durationSec)
        assertTrue(info.videos.any { it.formatId == "137" && it.height == 1080 })
        assertTrue(info.audios.any { it.formatId == "140" })

        val cached1080 = DirectStreamCache.find(url, "137", Kind.VIDEO, 1080)
        assertNotNull(cached1080)
        assertEquals("https://cdn.example/137.mp4", cached1080!!.videoUrl)
        assertEquals("https://cdn.example/140.m4a", cached1080.audioUrl)
        assertFalse(cached1080.progressive)
        assertFalse(cached1080.headers.keys.any { it.equals("Cookie", ignoreCase = true) })
    }

    @Test
    fun exact_native_rows_preserve_webm_opus_and_vp9_codecs() {
        val root = JSONObject("""{
            "playabilityStatus":{"status":"OK"},
            "videoDetails":{"title":"WebM","author":"test","lengthSeconds":"10"},
            "streamingData":{"adaptiveFormats":[
                {"itag":248,"url":"https://cdn.example/v.webm","mimeType":"video/webm; codecs=\"vp9\"","height":1080,"fps":30,"bitrate":500000},
                {"itag":251,"url":"https://cdn.example/a.webm","mimeType":"audio/webm; codecs=\"opus\"","bitrate":128000}
            ]}}
        """)
        val info = NativeYouTubeExtractor.parsePlayerJson("dQw4w9WgXcQ",root)!!
        assertTrue(info.videos.single().sub.contains("vp9"))
        assertTrue(info.audios.single().sub.contains("opus"))
        assertTrue(info.audios.single().sub.contains("webm"))
    }

    @Test
    fun youtube_playlist_browse_json_extracts_items() {
        assertEquals("PL12345", NativeYouTubePlaylist.playlistId("https://www.youtube.com/playlist?list=PL12345"))
        assertNull(NativeYouTubePlaylist.playlistId("https://www.youtube.com/watch?v=abc&list=RDabc"))

        val browse = JSONObject("""
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "playlistVideoRenderer": {
                              "videoId": "vid00000001",
                              "title": {"runs": [{"text": "Track One"}]},
                              "lengthSeconds": "185"
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent())
        val items = NativeYouTubePlaylist.parseBrowseJson(browse)
        assertEquals(1, items.size)
        assertEquals("vid00000001", items[0].videoId)
        assertEquals("Track One", items[0].title)
        assertEquals(185, items[0].duration)
    }

    @Test
    fun social_extractors_parse_fxtwitter_tiktok_and_reddit() {
        val twUrl = "https://x.com/user/status/123456"
        val twJson = JSONObject("""
            {
              "tweet": {
                "text": "Test clip",
                "author": {"screen_name": "tester"},
                "media": {
                  "videos": [{
                    "thumbnail_url": "https://pbs.twimg.com/thumb.jpg",
                    "formats": [
                      {"url": "https://video.twimg.com/ext_tw_video/1/pu/vid/720x1280/a.mp4", "container": "mp4", "bitrate": 2176000}
                    ]
                  }]
                }
              }
            }
        """.trimIndent())
        val twInfo = SocialExtractors.parseFxTwitterJson(twUrl, twJson)
        assertNotNull(twInfo)
        assertEquals("Test clip", twInfo!!.title)
        assertNotNull(DirectStreamCache.find(twUrl, "", Kind.VIDEO, 0))

        val rdUrl = "https://www.reddit.com/r/videos/comments/abc123/clip/"
        val rdJson = """
            [{"data":{"children":[{"data":{"title":"Reddit clip","author":"op","secure_media":{"reddit_video":{"fallback_url":"https://v.redd.it/xyz/DASH_720.mp4?source=fallback","height":720,"is_gif":false}}}}]}}]
        """.trimIndent()
        val rdInfo = SocialExtractors.parseRedditJson(rdUrl, rdJson)
        assertNotNull(rdInfo)
        val rdCached = DirectStreamCache.find(rdUrl, "", Kind.VIDEO, 720)
        assertEquals("https://v.redd.it/xyz/DASH_audio.mp4", rdCached?.audioUrl)
    }
}
