package com.mediahub.grabber

import org.json.JSONArray
import org.json.JSONObject

/** Backward compatible history array. Extra fields retain the complete queued plan. */
object JobPersistence {
    fun retained(jobs: List<Job>, keepFinished: Boolean): List<Job> =
        jobs.filter { !it.isFinished } + if (keepFinished)
            jobs.filter { it.isFinished }.sortedBy { it.finishedAt }.takeLast(200) else emptyList()

    fun encode(jobs: List<Job>): String {
        val arr = JSONArray()
        jobs.forEach { j ->
            arr.put(JSONObject().apply {
                    put("id", j.id); put("url", j.url); put("title", j.title)
                    put("uploader", j.uploader); put("kind", j.kind.name)
                    put("quality", j.qualityLabel); put("selector", j.selector)
                    put("audioFormat", j.audioFormat ?: "")
                    put("status", j.status.name); put("file", j.filePath ?: "")
                    put("warning", j.warning ?: ""); put("uri", j.mediaUri ?: ""); put("error", j.error ?: "")
                    put("createdAt", j.createdAt); put("finishedAt", j.finishedAt)
                    put("bytes", j.bytes)
                    put("displayName", j.displayName)
                    put("fav", j.favorite)
                    put("pidx", j.playlistIndex)
                    put("clip", j.clipRange); put("savePending", j.savePending); put("pendingOutputs", JSONArray(j.pendingOutputs))
                    put("playlist", j.playlist); put("merge", j.mergeOutput)
                    put("parallel", j.parallelHint)
                    put("args", JSONArray().apply {
                        j.extraArgs.forEach { (key, value) -> put(JSONArray().put(key).put(value)) }
                    })
                })
        }
        return arr.toString()
    }

    fun decode(text: String): List<Job> {
        val arr = JSONArray(text)
            val restored = ArrayList<Job>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                restored += Job(
                    id = o.optString("id", "h$i"),
                    url = o.optString("url"),
                    title = o.optString("title"),
                    uploader = o.optString("uploader"),
                    thumbnail = null,
                    kind = runCatching { Kind.valueOf(o.optString("kind", "VIDEO")) }.getOrDefault(Kind.VIDEO),
                    qualityLabel = o.optString("quality"),
                    selector = o.optString("selector"),
                    audioFormat = o.optString("audioFormat").ifEmpty { null },
                    status = runCatching { JobStatus.valueOf(o.optString("status", "DONE")) }.getOrDefault(JobStatus.DONE),
                    filePath = o.optString("file").ifEmpty { null },
                    mediaUri = o.optString("uri").ifEmpty { null },
                    error = o.optString("error").ifEmpty { null },
                    warning = o.optString("warning").ifEmpty { null },
                    createdAt = o.optLong("createdAt"),
                    finishedAt = o.optLong("finishedAt"),
                    bytes = o.optLong("bytes"),
                    displayName = o.optString("displayName"),
                    favorite = o.optBoolean("fav", false),
                    playlistIndex = o.optInt("pidx", 0),
                    clipRange = o.optString("clip"),
                    savePending = o.optBoolean("savePending", false) || o.optString("error").startsWith("Saved "),
                    pendingOutputs = o.optJSONArray("pendingOutputs")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
                    playlist = o.optBoolean("playlist", false),
                    mergeOutput = o.optBoolean("merge", false),
                    parallelHint = o.optInt("parallel", 1).coerceIn(1, 10),
                    extraArgs = o.optJSONArray("args")?.let { args ->
                        (0 until args.length()).mapNotNull { n ->
                            args.optJSONArray(n)?.let { pair -> pair.getString(0) to pair.optString(1) }
                        }
                    }.orEmpty()
                )
            }
        return restored.map {
            if (it.status == JobStatus.RUNNING) it.copy(status = JobStatus.QUEUED, eta = "", speed = "") else it
        }
    }
}
