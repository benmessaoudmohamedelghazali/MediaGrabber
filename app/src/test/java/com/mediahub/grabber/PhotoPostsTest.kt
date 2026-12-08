package com.mediahub.grabber

import com.mediahub.grabber.engine.PhotoPosts
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class PhotoPostsTest {
    private val source = "https://www.instagram.com/p/Example123/"
    private fun image(id: String, url: String = "https://cdn.example/$id.jpg") = JSONObject()
        .put("id", id).put("__typename", "GraphImage").put("display_url", url)
        .put("dimensions", JSONObject().put("width", 1080).put("height", 1350))
    private fun wrapped(o: JSONObject) = "<html><script type=\"application/json\">${JSONObject().put("data", o)}</script></html>"
    private fun post(vararg items: JSONObject): JSONObject = JSONObject().put("shortcode", "Example123")
        .put("__typename", "GraphSidecar").put("edge_sidecar_to_children", JSONObject().put("edges", JSONArray().apply {
            items.forEach { put(JSONObject().put("node", it)) }
        }))
    @Test fun single_photo_is_not_a_video_or_audio() {
        val p = PhotoPosts.parse(source, wrapped(image("one").put("shortcode", "Example123")))!!
        assertEquals(1, p.photos.size); assertFalse(p.hasVideo)
        assertEquals(Kind.IMAGE, p.rows().single().kind)
        assertEquals("photo-1", p.rows().single().formatId)
    }
    @Test fun carousel_preserves_order_and_offers_all_plus_individual_rows() {
        val p = PhotoPosts.parse(source, wrapped(post(image("b"), image("a"))))!!
        assertEquals(listOf("https://cdn.example/b.jpg", "https://cdn.example/a.jpg"), p.photos.map { it.url })
        assertEquals(listOf("photos-all", "photo-1", "photo-2"), p.rows().map { it.formatId })
        assertEquals(2, p.rows()[0].photoCount)
    }
    @Test fun mixed_carousel_ignores_video_cover_but_keeps_video_flag() {
        val video = image("cover").put("__typename", "GraphVideo").put("is_video", true).put("video_url", "https://cdn.example/video.mp4")
        val p = PhotoPosts.parse(source, wrapped(post(image("one"), video, image("two"))))!!
        assertTrue(p.hasVideo); assertEquals(2, p.photos.size)
        assertFalse(p.photos.any { "cover" in it.url })
    }
    @Test fun video_only_does_not_turn_into_a_photo() {
        val video = image("cover").put("shortcode", "Example123").put("is_video", true)
        assertNull(PhotoPosts.parse(source, wrapped(video)))
    }
    @Test fun avatar_og_thumbnail_and_recommended_posts_are_not_downloads() {
        val html = "<meta property=\"og:image\" content=\"https://cdn.example/cover.jpg\"><img src=\"https://cdn.example/avatar.jpg\">" +
            wrapped(JSONObject().put("recommendations", JSONArray().put(image("other").put("shortcode", "Example123"))))
        assertNull(PhotoPosts.parse(source, html))
    }
    @Test fun unrelated_shortcode_is_not_selected() {
        assertNull(PhotoPosts.parse(source, wrapped(image("wrong").put("shortcode", "Other"))))
    }
    @Test fun highest_available_image_variant_selected() {
        val o = image("one").put("shortcode", "Example123").put("display_resources", JSONArray()
            .put(JSONObject().put("src", "https://cdn.example/small.jpg").put("config_width", 320))
            .put(JSONObject().put("src", "https://cdn.example/large.jpg").put("config_width", 1440).put("config_height", 1800)))
        val p = PhotoPosts.parse(source, wrapped(o))!!
        assertEquals("https://cdn.example/large.jpg", p.photos.single().url)
        assertEquals(1440, p.photos.single().width)
    }
    @Test fun rest_style_carousel_is_supported() {
        fun rest(id: String, width: Int) = JSONObject().put("media_type", 1).put("image_versions2", JSONObject().put("candidates", JSONArray()
            .put(JSONObject().put("url", "https://cdn.example/$id.jpg").put("width", width).put("height", 900))))
        val o = JSONObject().put("code", "Example123").put("media_type", 8).put("carousel_media", JSONArray().put(rest("first", 1080)).put(rest("second", 720)))
        assertEquals(2, PhotoPosts.parse(source, wrapped(o))!!.photos.size)
    }
    @Test fun duplicate_urls_are_deduplicated_without_reordering() {
        assertEquals(2, PhotoPosts.parse(source, wrapped(post(image("a"), image("a"), image("b"))))!!.photos.size)
    }
    @Test fun unsafe_schemes_and_embedded_credentials_are_rejected() {
        val o = post(image("a", "file:///etc/passwd"), image("b", "https://user:secret@cdn.example/a.jpg"), image("c", "http://cdn.example/a.jpg"))
        assertNull(PhotoPosts.parse(source, wrapped(o)))
    }
    @Test fun corrupt_or_login_pages_return_no_photos() {
        for (html in listOf("<html>Login required</html>", "<script>{broken</script>", "", "a".repeat(2*1024*1024+1)))
            assertNull(PhotoPosts.parse(source, html))
    }
    @Test fun photo_limit_is_bounded() {
        val o = post(*(1..150).map { image("$it") }.toTypedArray())
        assertEquals(PhotoPosts.MAX_PHOTOS, PhotoPosts.parse(source, wrapped(o))!!.photos.size)
    }
    @Test fun facebook_post_photo_attachments_are_scoped_to_requested_id() {
        fun fb(id: String) = JSONObject().put("__typename", "Photo").put("id", id)
            .put("image", JSONObject().put("uri", "https://cdn.example/$id.jpg").put("width", 1200).put("height", 900))
        val o = JSONObject().put("post_id", "12345").put("attachments", JSONArray()
            .put(JSONObject().put("media", fb("one")))
            .put(JSONObject().put("subattachments", JSONObject().put("nodes", JSONArray().put(JSONObject().put("media", fb("two")))))))
        val p = PhotoPosts.parse("https://www.facebook.com/user/posts/12345", wrapped(o))!!
        assertEquals(2, p.photos.size)
        assertNull(PhotoPosts.parse("https://www.facebook.com/user/posts/99999", wrapped(o)))
    }
    @Test fun facebook_video_thumbnail_is_not_an_attachment_photo() {
        val o = JSONObject().put("post_id", "12345").put("attachments", JSONArray().put(JSONObject().put("media",
            JSONObject().put("__typename", "Video").put("image", JSONObject().put("uri", "https://cdn.example/cover.jpg")))))
        assertNull(PhotoPosts.parse("https://www.facebook.com/user/posts/12345", wrapped(o)))
    }
    @Test fun tiktok_photo_post_images_are_in_order() {
        val o = JSONObject().put("id", "12345").put("imagePost", JSONObject().put("images", JSONArray().put(JSONObject()
            .put("imageURL", JSONObject().put("urlList", JSONArray().put("https://cdn.example/slide.webp"))))))
        assertEquals(1, PhotoPosts.parse("https://www.tiktok.com/@user/photo/12345", wrapped(o))!!.photos.size)
    }
    @Test fun direct_image_links_are_not_video_presets() {
        assertTrue(PhotoPosts.directImage("https://cdn.example/a.JPG?token=x"))
        assertFalse(PhotoPosts.directImage("https://example.com/video.mp4"))
        assertFalse(PhotoPosts.directImage("http://cdn.example/a.jpg"))
        val m = Ytdlp.quickInfo("https://cdn.example/a.jpg")
        assertTrue(m.hasFormats); assertTrue(m.videos.isEmpty()); assertTrue(m.audios.isEmpty()); assertEquals(1, m.images.size)
    }
    @Test fun signatures_detect_real_image_containers_not_html() {
        assertEquals("jpg", PhotoTransfer.extension(byteArrayOf(-1, -40, -1, 0)))
        assertEquals("png", PhotoTransfer.extension(byteArrayOf(-119) + "PNG\r\n\u001a\n".toByteArray()))
        assertEquals("webp", PhotoTransfer.extension("RIFF1234WEBPmore".toByteArray()))
        assertEquals("gif", PhotoTransfer.extension("GIF89a".toByteArray()))
        assertEquals("avif", PhotoTransfer.extension(byteArrayOf(0,0,0,24) + "ftypavif".toByteArray()))
        assertNull(PhotoTransfer.extension("<html>Login</html>".toByteArray()))
        assertNull(PhotoTransfer.extension(byteArrayOf()))
        assertNull(PhotoTransfer.extension(byteArrayOf(0,0,0,24) + "ftypmp42".toByteArray()))
    }
    @Test fun image_files_require_explicit_image_job_and_covers_stay_excluded() {
        val root = Files.createTempDirectory("photo-test").toFile()
        try {
            val cover = java.io.File(root, "cover.jpg").apply { writeText("fixture") }
            assertFalse(JobFiles.publishable(root, cover)); assertFalse(JobFiles.publishable(root, cover, Kind.VIDEO))
            assertTrue(JobFiles.publishable(root, cover, Kind.IMAGE))
            val partial = java.io.File(root, "image.jpg.part").apply { writeText("fixture") }
            assertFalse(JobFiles.publishable(root, partial, Kind.IMAGE))
        } finally { root.deleteRecursively() }
    }
    @Test fun image_job_has_no_native_video_plan_audio_conversion_or_clip() {
        val row = FormatRow(Kind.IMAGE, "photo-1", "Photo 1", "", 0, 0, 0, true, 1)
        val j = Enqueuer.buildJob(source, "Post", "Author", Kind.IMAGE, row, row.label, audioFormat="mp3", clipRange="0-10")
        assertEquals("photo-1", j.selector); assertTrue(j.extraArgs.isEmpty()); assertFalse(j.mergeOutput)
        assertNull(j.audioFormat); assertEquals("", j.clipRange); assertFalse(j.playlist)
        assertEquals(j, JobPersistence.decode(JobPersistence.encode(listOf(j))).single())
    }
    @Test fun gallery_keeps_images_out_of_video_and_audio_filters() {
        val m = SavedMedia("1", "j", "content://media/images/1", "Photo", "photo.jpg", "image/jpeg", 12, 1)
        val v = m.copy(id="2", uri="content://media/video/2", mime="video/mp4"); val a=m.copy(id="3", uri="content://media/audio/3", mime="audio/mpeg")
        val list=listOf(m,v,a)
        assertEquals(listOf(m), CatalogRules.query(list,"image","","name"))
        assertEquals(listOf(v), CatalogRules.query(list,"video","","name"))
        assertEquals(listOf(a), CatalogRules.query(list,"audio","","name"))
        assertEquals(3, CatalogRules.query(list,"all","","name").size)
        val canonical = list.map { it.copy(id=CatalogRules.id(it.uri)) }
        assertEquals(canonical, CatalogRules.decode(CatalogRules.encode(canonical)))
    }
    @Test fun modern_logged_out_media_matches_numeric_post_id() {
        val image = JSONObject().put("pk", "1").put("media_type", 1).put("image_versions2", JSONObject().put("candidates", JSONArray()
            .put(JSONObject().put("url", "https://cdn.example/modern.jpg").put("width", 1080).put("height", 1350))))
        val root=JSONObject().put("data",JSONObject().put("xig_polaris_media",JSONObject().put("if_not_gated_logged_out",image)))
        assertEquals(1,PhotoPosts.parse("https://www.instagram.com/p/B/",root.toString())!!.photos.size)
        assertNull(PhotoPosts.parse("https://www.instagram.com/p/C/",root.toString()))
    }
    @Test fun guest_form_uses_only_public_page_token_and_scoped_media_id() {
        val html="""["LSD",[],{"token":"PUBLIC_TOKEN_123"},123]"""
        val form=PhotoPosts.instagramGuestForm("https://www.instagram.com/p/B/",html)!!
        val params=form.split('&').associate { val p=it.split('=',limit=2);p[0] to java.net.URLDecoder.decode(p[1],"UTF-8") }
        assertEquals("PUBLIC_TOKEN_123",params["lsd"])
        assertEquals("1",JSONObject(params["variables"]!!).getString("media_id"))
        assertNull(PhotoPosts.instagramGuestForm("https://evil-instagram.com/p/B/",html))
        assertNull(PhotoPosts.instagramGuestForm("https://www.instagram.com/p/B/","missing token"))
        assertNull(PhotoPosts.instagramGuestForm("https://www.instagram.com/p/"+"B".repeat(30)+"/",html))
    }
    @Test fun facebook_new_post_ids_and_story_links_are_recognized() {
        val photo=JSONObject().put("__typename","Photo").put("image",JSONObject().put("uri","https://cdn.example/fb.jpg"))
        val root=JSONObject().put("post_id","pfbidABC123").put("attachments",JSONArray().put(JSONObject().put("media",photo)))
        assertEquals(1,PhotoPosts.parse("https://www.facebook.com/user/posts/pfbidABC123",wrapped(root))!!.photos.size)
        root.put("post_id","12345")
        assertEquals(1,PhotoPosts.parse("https://www.facebook.com/story.php?story_fbid=12345&id=999",wrapped(root))!!.photos.size)
    }

}
