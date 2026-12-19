package com.mediahub.grabber.engine

import com.mediahub.grabber.FormatRow
import com.mediahub.grabber.Kind
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/** Public, post-scoped images only. Never scan <img>, avatars, OG covers or video thumbnails. */
object PhotoPosts {
    data class Photo(val url: String, val width: Int = 0, val height: Int = 0)
    data class Post(val title: String, val photos: List<Photo>, val hasVideo: Boolean = false) {
        fun rows(): List<FormatRow> = buildList {
            if (photos.size > 1) add(FormatRow(Kind.IMAGE, "photos-all", "Detected photos (${photos.size})",
                "Save the detected photos in post order", 0, 0, 0, true, Long.MAX_VALUE, photoCount = photos.size))
            photos.forEachIndexed { i, p -> add(FormatRow(Kind.IMAGE, "photo-${i + 1}", "Photo ${i + 1}",
                if (p.width > 0 && p.height > 0) "${p.width} × ${p.height}" else "Available image · size unknown",
                0, p.height, 0, true, (photos.size - i).toLong())) }
        }
    }
    private data class Cached(val until: Long, val post: Post)
    private val cache = LinkedHashMap<String, Cached>(16, .75f, true)
    const val MAX_PHOTOS = 100
    private val ua = "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private fun instagramNumericId(code: String): String? = runCatching {
        require(code.length in 1..28)
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        var number = java.math.BigInteger.ZERO
        for (char in code) {
            val digit = alphabet.indexOf(char)
            require(digit >= 0)
            number = number.multiply(java.math.BigInteger.valueOf(64)).add(java.math.BigInteger.valueOf(digit.toLong()))
        }
        number.toString()
    }.getOrNull()
    private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "heic", "heif")
    fun directImage(url: String): Boolean = StreamSafety.webUrl(url) && runCatching {
        URI(url).path.substringAfterLast('.').lowercase() in imageExtensions
    }.getOrDefault(false)
    fun supports(url: String): Boolean {
        if (directImage(url)) return true
        val u = runCatching { URI(url) }.getOrNull() ?: return false
        val h = u.host?.lowercase() ?: return false
        return u.scheme == "https" && (h == "instagram.com" || h.endsWith(".instagram.com") ||
            h == "facebook.com" || h.endsWith(".facebook.com") || h == "reddit.com" || h.endsWith(".reddit.com") ||
            h == "tiktok.com" || h.endsWith(".tiktok.com"))
    }
    @Synchronized fun clear() = cache.clear()
    @Synchronized fun cached(url: String): Post? {
        val c = cache[url] ?: return null
        if (System.currentTimeMillis() >= c.until) { cache.remove(url); return null }
        return c.post
    }
    @Synchronized fun remember(url: String, post: Post) {
        if (post.photos.isEmpty()) return
        cache[url] = Cached(System.currentTimeMillis() + 90_000, post)
        while (cache.size > 24) cache.remove(cache.keys.first())
    }
    suspend fun extract(url: String, timeoutMs: Long = 5000, cancelled: () -> Boolean = { false }, fresh: Boolean = false): Post? {
        if (!supports(url)) {
            com.mediahub.grabber.Diag.add("photo", "unsupported URL: $url")
            return null
        }
        if (!fresh) cached(url)?.let { 
            com.mediahub.grabber.Diag.add("photo", "cache hit: ${it.photos.size} photos")
            return it 
        }
        if (directImage(url)) {
            com.mediahub.grabber.Diag.add("photo", "direct image URL")
            return Post("Photo", listOf(Photo(url))).also { remember(url, it) }
        }
        return NativeHttp.budget(timeoutMs, cancelled) {
            try {
                val html = NativeHttp.requestPublicPage(url, mapOf("User-Agent" to ua, "Accept" to "text/html,application/json"))
                if (html == null) {
                    com.mediahub.grabber.Diag.add("photo", "HTTP request failed or returned null")
                    return@budget null
                }
                com.mediahub.grabber.Diag.add("photo", "fetched ${html.length} bytes")
                var post = parse(url, html)
                if (post != null) {
                    com.mediahub.grabber.Diag.add("photo", "parsed ${post.photos.size} photos from HTML")
                }
                // The current logged-out website often defers post data to a public GraphQL request.
                // Use only the guest page token; never read account cookies or request gated media.
                if (post == null) {
                    val form = instagramGuestForm(url, html)
                    if (form != null) {
                        com.mediahub.grabber.Diag.add("photo", "trying Instagram GraphQL fallback")
                        val lsd = java.net.URLDecoder.decode(form.substringAfter("lsd=").substringBefore('&'), "UTF-8")
                        val data = NativeHttp.request("https://www.instagram.com/api/graphql", mapOf(
                            "User-Agent" to ua, "Accept" to "application/json", "X-FB-LSD" to lsd,
                            "X-IG-App-ID" to "936619743392459", "X-FB-Friendly-Name" to "PolarisLoggedOutDesktopWWWPostRootContentQuery",
                            "Origin" to "https://www.instagram.com", "Referer" to "https://www.instagram.com/"
                        ), body = form, bodyType = "application/x-www-form-urlencoded")
                        if (data != null) {
                            com.mediahub.grabber.Diag.add("photo", "GraphQL returned ${data.length} bytes")
                            post = parse(url, data)
                            if (post != null) {
                                com.mediahub.grabber.Diag.add("photo", "parsed ${post.photos.size} photos from GraphQL")
                            } else {
                                com.mediahub.grabber.Diag.add("photo", "GraphQL parse failed")
                            }
                        } else {
                            com.mediahub.grabber.Diag.add("photo", "GraphQL request failed")
                        }
                    } else {
                        com.mediahub.grabber.Diag.add("photo", "no Instagram guest form (LSD token or media ID extraction failed)")
                    }
                    // oEmbed fallback: works for public single-photo posts, returns thumbnail URL
                    if (post == null) {
                        val uri = runCatching { java.net.URI(url) }.getOrNull()
                        val host = uri?.host?.lowercase().orEmpty()
                        if (host == "instagram.com" || host.endsWith(".instagram.com")) {
                            com.mediahub.grabber.Diag.add("photo", "trying Instagram oEmbed fallback")
                            try {
                                val oembedUrl = "https://api.instagram.com/oembed/?url=" + java.net.URLEncoder.encode(url, "UTF-8")
                                val oembedJson = NativeHttp.request(oembedUrl, mapOf("User-Agent" to ua, "Accept" to "application/json"))
                                if (oembedJson != null) {
                                    val oembed = JSONObject(oembedJson)
                                    val type = oembed.optString("type")
                                    val thumbnail = oembed.optString("thumbnail_url")
                                    val title = oembed.optString("title").ifBlank { "Instagram post" }
                                    if (type == "photo" && StreamSafety.webUrl(thumbnail)) {
                                        post = Post(title.take(160), listOf(Photo(thumbnail)))
                                        com.mediahub.grabber.Diag.add("photo", "oEmbed returned 1 photo")
                                    } else if (type == "video") {
                                        com.mediahub.grabber.Diag.add("photo", "oEmbed says this is a video post, not extracting")
                                    } else {
                                        com.mediahub.grabber.Diag.add("photo", "oEmbed: type=$type thumbnail=${if (thumbnail.isNotEmpty()) "present" else "missing"}")
                                    }
                                } else {
                                    com.mediahub.grabber.Diag.add("photo", "oEmbed request failed")
                                }
                            } catch (e: Exception) {
                                com.mediahub.grabber.Diag.add("photo", "oEmbed exception: ${e.javaClass.simpleName}: ${e.message}")
                            }
                        }
                    }
                }
                if (post != null) remember(url, post)
                else com.mediahub.grabber.Diag.add("photo", "extraction failed: no photos found")
                post
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { 
                com.mediahub.grabber.Diag.add("photo", "exception: ${e.javaClass.simpleName}: ${e.message}")
                null 
            }
        }
    }
    internal fun instagramGuestForm(source: String, html: String): String? {
        val uri = runCatching { URI(source) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        if (host != "instagram.com" && !host.endsWith(".instagram.com")) return null
        val code = Regex("/(?:p|reel|tv)/([A-Za-z0-9_-]+)").find(uri.path.orEmpty())?.groupValues?.get(1)
        if (code == null) {
            com.mediahub.grabber.Diag.add("photo", "guest form: no post code in path ${uri.path}")
            return null
        }
        val mediaId = instagramNumericId(code)
        if (mediaId == null) {
            com.mediahub.grabber.Diag.add("photo", "guest form: numeric ID conversion failed for code=$code")
            return null
        }
        val token = Regex("\"LSD\"\\s*,\\s*\\[\\]\\s*,\\s*\\{\\s*\"token\"\\s*:\"([A-Za-z0-9_-]{8,256})\"").find(html)?.groupValues?.get(1)
        if (token == null) {
            com.mediahub.grabber.Diag.add("photo", "guest form: LSD token not found in HTML (${html.length} bytes)")
            return null
        }
        com.mediahub.grabber.Diag.add("photo", "guest form: public guest token acquired; request prepared")
        val params = linkedMapOf(
            "lsd" to token, "fb_api_caller_class" to "RelayModern",
            "fb_api_req_friendly_name" to "PolarisLoggedOutDesktopWWWPostRootContentQuery",
            "server_timestamps" to "true", "variables" to JSONObject().put("media_id", mediaId).toString(),
            "doc_id" to "27130156389949648"
        )
        return params.entries.joinToString("&") { (k, v) -> java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8") }
    }
    /** Deterministic parser entry point for fixtures. No requests, cookies or private endpoints. */
    fun parse(source: String, html: String): Post? {
        if (html.length > 2 * 1024 * 1024) return null
        val uri = runCatching { URI(source) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        val photos = mutableListOf<Photo>()
        var video = false
        var title = "Post photos"
        var visited = 0
        fun add(value: String, w: Int = 0, h: Int = 0) {
            val url = value.replace("&amp;", "&")
            if (photos.size < MAX_PHOTOS && StreamSafety.webUrl(url) && photos.none { it.url == url })
                photos.add(Photo(url, w.coerceAtLeast(0), h.coerceAtLeast(0)))
        }
        fun best(arr: JSONArray?, key: String) {
            if (arr == null) return
            val candidates = (0 until minOf(arr.length(), 100)).mapNotNull { arr.optJSONObject(it) }
            val p = candidates.filter { StreamSafety.webUrl(it.optString(key)) }
                .maxByOrNull { it.optLong("width", 0).coerceIn(0, 100000) * it.optLong("height", 0).coerceIn(0, 100000) }
            if (p != null) add(p.optString(key), p.optInt("width"), p.optInt("height"))
        }
        fun instagramItem(o: JSONObject) {
            val type = o.optString("__typename")
            val mediaType = o.optInt("media_type")
            if (o.optBoolean("is_video") || mediaType == 2 || type.endsWith("GraphVideo") || o.has("video_url") || o.has("video_versions")) {
                video = true; return
            }
            if (type.endsWith("GraphImage") || mediaType == 1 || o.has("display_resources") || o.has("image_versions2")) {
                val resources = o.optJSONArray("display_resources")
                if (resources != null) {
                    val p = (0 until minOf(resources.length(), 100)).mapNotNull { resources.optJSONObject(it) }
                        .filter { StreamSafety.webUrl(it.optString("src")) }.maxByOrNull { it.optLong("config_width") }
                    if (p != null) add(p.optString("src"), p.optInt("config_width"), p.optInt("config_height"))
                } else if (o.optJSONObject("image_versions2") != null) {
                    best(o.optJSONObject("image_versions2")?.optJSONArray("candidates"), "url")
                } else {
                    val d = o.optJSONObject("dimensions")
                    add(o.optString("display_url"), d?.optInt("width") ?: 0, d?.optInt("height") ?: 0)
                }
            }
        }
        fun instagramPost(o: JSONObject) {
            val caption = o.optJSONObject("caption")?.optString("text")
                ?: o.optJSONObject("edge_media_to_caption")?.optJSONArray("edges")?.optJSONObject(0)
                    ?.optJSONObject("node")?.optString("text")
            if (!caption.isNullOrBlank()) title = caption.take(160)
            val carousel = o.optJSONArray("carousel_media")
            val edges = o.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
            when {
                carousel != null -> for (i in 0 until minOf(carousel.length(), MAX_PHOTOS)) carousel.optJSONObject(i)?.let { instagramItem(it) }
                edges != null -> for (i in 0 until minOf(edges.length(), MAX_PHOTOS)) edges.optJSONObject(i)?.optJSONObject("node")?.let { instagramItem(it) }
                else -> instagramItem(o)
            }
        }
        fun fbPhoto(o: JSONObject) {
            val type = o.optString("__typename").lowercase()
            if (type.contains("video") || o.has("playable_url")) { video = true; return }
            // Only explicit Photo media, never arbitrary image nodes such as profile pictures.
            if (type == "photo") {
                val image = o.optJSONObject("image") ?: o.optJSONObject("large_share_image")
                    ?: o.optJSONObject("photo_image") ?: o.optJSONObject("viewer_image")
                if (image != null) add(image.optString("uri").ifEmpty { image.optString("url") }, image.optInt("width"), image.optInt("height"))
            }
        }
        fun attachments(value: Any?, depth: Int = 0) {
            if (depth > 12 || photos.size >= MAX_PHOTOS || ++visited > 15000) return
            if (value is JSONObject) {
                fbPhoto(value)
                for (key in listOf("attachments", "subattachments", "all_subattachments", "nodes", "edges", "node", "media", "target", "styles", "attachment"))
                    value.opt(key)?.let { attachments(it, depth + 1) }
            } else if (value is JSONArray) for (i in 0 until minOf(value.length(), 200)) attachments(value.opt(i), depth + 1)
        }
        val instagramCode = Regex("/(?:p|reel|tv)/([A-Za-z0-9_-]+)").find(uri.path.orEmpty())?.groupValues?.get(1)
        val numericId = instagramCode?.let { instagramNumericId(it) }
        val fbId = Regex("(?:[?&](?:fbid|story_fbid)=|/posts/|/photos/(?:[^/?]+/)?|/photo/|/permalink/)([A-Za-z0-9]+)").find(source)?.groupValues?.get(1)
        fun walk(value: Any?, depth: Int = 0) {
            if (depth > 40 || photos.size >= MAX_PHOTOS || ++visited > 15000) return
            if (value is JSONObject) {
                if (host == "instagram.com" || host.endsWith(".instagram.com")) {
                    if (instagramCode != null && (value.optString("shortcode") == instagramCode || value.optString("code") == instagramCode ||
                        numericId != null && (value.optString("pk").substringBefore('_') == numericId || value.optString("id").substringBefore('_') == numericId) &&
                            (value.has("image_versions2") || value.has("carousel_media") || value.has("display_url")))) {
                        instagramPost(value); return
                    }
                } else if (host == "facebook.com" || host.endsWith(".facebook.com")) {
                    if (fbId != null && (value.optString("post_id") == fbId || value.optString("id") == fbId ||
                        value.optString("story_fbid") == fbId)) {
                        attachments(value)
                        value.optJSONObject("message")?.optString("text")?.takeIf { it.isNotBlank() }?.let { title = it.take(160) }
                        return
                    }
                } else if (host == "tiktok.com" || host.endsWith(".tiktok.com")) {
                    val id = Regex("/(?:photo|video)/([0-9]+)").find(uri.path.orEmpty())?.groupValues?.get(1)
                    if (id != null && value.optString("id") == id) {
                        val imgs = value.optJSONObject("imagePost")?.optJSONArray("images")
                        if (imgs != null) for (i in 0 until minOf(imgs.length(), MAX_PHOTOS)) {
                            val item = imgs.optJSONObject(i) ?: continue
                            val image = item.optJSONObject("imageURL") ?: continue
                            val urls = image.optJSONArray("urlList") ?: continue
                            for (j in 0 until minOf(urls.length(), 10)) {
                                val u = urls.optString(j)
                                if (StreamSafety.webUrl(u)) { add(u, item.optInt("imageWidth"), item.optInt("imageHeight")); break }
                            }
                        }
                        if (value.optString("desc").isNotBlank()) title = value.optString("desc").take(160)
                        return
                    }
                }
                // JSON-LD only when it describes the requested page, not a VideoObject's thumbnail.
                val type = value.optString("@type")
                val canonical = value.optString("url").substringBefore('?').trimEnd('/')
                val requested = source.substringBefore('?').trimEnd('/')
                if (type in setOf("ImageObject", "ImageGallery") && canonical == requested) {
                    if (type == "ImageObject") add(value.optString("contentUrl"), value.optInt("width"), value.optInt("height"))
                    val media = value.optJSONArray("associatedMedia")
                    if (media != null) for (i in 0 until minOf(media.length(), MAX_PHOTOS)) {
                        val m = media.optJSONObject(i) ?: continue
                        if (m.optString("@type") == "ImageObject") add(m.optString("contentUrl"), m.optInt("width"), m.optInt("height"))
                    }
                }
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key !in setOf("owner", "user", "author", "comments", "edge_media_to_comment", "recommendations", "related_posts", "related", "suggested_users"))
                        walk(value.opt(key), depth + 1)
                }
            } else if (value is JSONArray) for (i in 0 until minOf(value.length(), 500)) walk(value.opt(i), depth + 1)
        }
        // JSON responses and JSON-bearing scripts; never regex-extract arbitrary image URLs from HTML.
        if (html.trimStart().startsWith("{")) runCatching { walk(JSONObject(html)) }
        if (html.trimStart().startsWith("[")) runCatching { walk(JSONArray(html)) }
        val scripts = Regex("<script\\b[^>]*>([\\s\\S]*?)</script\\s*>", RegexOption.IGNORE_CASE)
        for (match in scripts.findAll(html).take(200)) {
            val text = match.groupValues[1].trim().replaceFirst(Regex("^window\\._sharedData\\s*=\\s*"), "").removeSuffix(";")
            if (text.startsWith("{")) runCatching { walk(JSONObject(text)) }
            else if (text.startsWith("[")) runCatching { walk(JSONArray(text)) }
        }
        return photos.takeIf { it.isNotEmpty() }?.let { Post(title, it.toList(), video) }
    }
}
