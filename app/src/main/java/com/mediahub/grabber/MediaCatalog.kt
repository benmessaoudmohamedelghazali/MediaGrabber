package com.mediahub.grabber

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Catalog entries represent published files, not transient queue jobs. Never trimmed with history. */
data class SavedMedia(
    val id: String, val jobId: String, val uri: String, val title: String, val name: String,
    val mime: String, val bytes: Long, val savedAt: Long, val favorite: Boolean = false, val sourcePath: String = ""
) { val audio get() = mime.startsWith("audio/"); val image get() = mime.startsWith("image/") }

object CatalogRules {
    fun id(uri: String): String = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray())
        .joinToString("") { "%02x".format(it) }
    fun query(items: List<SavedMedia>, type: String, search: String, sort: String): List<SavedMedia> {
        val selected = items.filter { m ->
            (type == "all" || type == "audio" && m.audio || type == "video" && !m.audio && !m.image || type == "image" && m.image || type == "favorites" && m.favorite) &&
                (search.isBlank() || (m.title + " " + m.name).contains(search.trim(), true))
        }
        return when (sort) {
            "oldest" -> selected.sortedWith(compareBy<SavedMedia> { it.savedAt }.thenBy { it.id })
            "name" -> selected.sortedWith(compareBy<SavedMedia> { it.title.lowercase() }.thenBy { it.id })
            "size" -> selected.sortedWith(compareByDescending<SavedMedia> { it.bytes }.thenBy { it.id })
            else -> selected.sortedWith(compareByDescending<SavedMedia> { it.savedAt }.thenBy { it.id })
        }
    }
    /** True when a batch favorite action should un-favorite (only when every chosen item is already favorited). */
    fun batchFavoriteTarget(currentFlags: List<Boolean>): Boolean =
        !(currentFlags.isNotEmpty() && currentFlags.all { it })

    fun applyFavorite(items: List<SavedMedia>, ids: Collection<String>, value: Boolean): List<SavedMedia> {
        if (ids.isEmpty()) return items
        val target = ids.toSet()
        return items.map { if (it.id in target && it.favorite != value) it.copy(favorite = value) else it }
    }

    fun removeByIds(items: List<SavedMedia>, ids: Collection<String>): List<SavedMedia> {
        if (ids.isEmpty()) return items
        val target = ids.toSet()
        return items.filterNot { it.id in target }
    }

    fun encode(items: List<SavedMedia>): String = JSONArray().apply { items.forEach { m ->
        put(JSONObject().apply {
            put("id", m.id); put("job", m.jobId); put("uri", m.uri); put("title", m.title)
            put("name", m.name); put("mime", m.mime); put("bytes", m.bytes); put("at", m.savedAt); put("fav", m.favorite); put("source", m.sourcePath)
        })
    } }.toString()
    fun decode(text: String): List<SavedMedia> {
        val a = JSONArray(text)
        return (0 until a.length()).map { i -> a.getJSONObject(i).let { o ->
            val uri = o.getString("uri")
            require(uri.startsWith("content://"))
            SavedMedia(id(uri), o.optString("job"), uri, o.optString("title"), o.optString("name"),
                o.optString("mime"), o.optLong("bytes"), o.optLong("at"), o.optBoolean("fav"), o.optString("source"))
        } }.distinctBy { it.id }
    }
}

object MediaCatalog {
    private val mutable = MutableStateFlow<List<SavedMedia>>(emptyList())
    val items: StateFlow<List<SavedMedia>> = mutable
    private var loaded = false
    private var corrupt = false
    @Synchronized fun load(ctx: Context) {
        if (loaded) return
        val f = File(ctx.filesDir, "media-catalog.json")
        if (f.exists() || File(f.path + ".bak").exists()) {
            try { mutable.value = CatalogRules.decode(AtomicFile(f).openRead().bufferedReader().use { it.readText() }) }
            catch (e: Exception) { corrupt = true; Diag.add("catalog", "Catalog read failed; original preserved: ${e.javaClass.simpleName}") }
        }
        loaded = true
    }
    @Synchronized private fun commit(ctx: Context, list: List<SavedMedia>) {
        check(!corrupt) { "Media catalog needs recovery; original file preserved" }
        val atomic = AtomicFile(File(ctx.filesDir, "media-catalog.json"))
        val stream = atomic.startWrite()
        try { stream.write(CatalogRules.encode(list).toByteArray()); atomic.finishWrite(stream) }
        catch (e: Exception) { atomic.failWrite(stream); throw e }
        mutable.value = list
    }
    @Synchronized fun record(ctx: Context, job: Job, uri: String, name: String, bytes: Long, mime: String?, sourcePath: String = "") {
        require(uri.startsWith("content://")); load(ctx)
        val id = CatalogRules.id(uri)
        if (mutable.value.any { it.id == id }) return
        val type = mime?.takeIf { it.startsWith("audio/") || it.startsWith("video/") || it.startsWith("image/") }
            ?: if (job.kind == Kind.AUDIO) "audio/*" else if (job.kind == Kind.IMAGE) "image/*" else "video/*"
        commit(ctx, mutable.value + SavedMedia(id, job.id, uri, name.substringBeforeLast('.').ifBlank { job.title }, name, type, bytes,
            System.currentTimeMillis(), job.favorite, sourcePath))
    }
    @Synchronized fun backfill(ctx: Context, jobs: List<Job>) {
        load(ctx)
        check(!corrupt) { "Media catalog needs recovery" }
        val known = mutable.value.mapTo(mutableSetOf()) { it.id }
        val additions = jobs.mapNotNull { job ->
            val uri = job.mediaUri?.takeIf { it.startsWith("content://") } ?: return@mapNotNull null
            val id = CatalogRules.id(uri)
            if (!known.add(id)) return@mapNotNull null
            SavedMedia(id, job.id, uri, job.title, job.title,
                if (job.kind == Kind.AUDIO) "audio/*" else if (job.kind == Kind.IMAGE) "image/*" else "video/*", job.bytes,
                job.finishedAt.takeIf { it > 0 } ?: job.createdAt, job.favorite)
        }
        if (additions.isNotEmpty()) commit(ctx, mutable.value + additions)
    }
    @Synchronized fun favorite(ctx: Context, id: String) {
        load(ctx); commit(ctx, mutable.value.map { if (it.id == id) it.copy(favorite = !it.favorite) else it })
    }
    @Synchronized fun forgetDeleted(ctx: Context, id: String) {
        forgetDeleted(ctx, listOf(id))
    }
    /** Batch favorite update with a single catalog write. */
    @Synchronized fun setFavorite(ctx: Context, ids: Collection<String>, value: Boolean) {
        load(ctx)
        val updated = CatalogRules.applyFavorite(mutable.value, ids, value)
        if (updated != mutable.value) commit(ctx, updated)
    }
    /** Batch catalog cleanup with a single catalog write (called only after verifying files were deleted). */
    @Synchronized fun forgetDeleted(ctx: Context, ids: Collection<String>) {
        load(ctx)
        val updated = CatalogRules.removeByIds(mutable.value, ids)
        if (updated.size != mutable.value.size) commit(ctx, updated)
    }
}
