package com.mediahub.grabber

import android.content.Context
import android.net.Uri
import java.io.File

internal class DownloadOutputPublisher(
    private val context: Context,
    private val active: (Job) -> Boolean,
    private val stage: (Job, Int) -> Unit,
    private val notify: (String, String, Int, Boolean) -> Unit,
    private val notifyDone: (String, String, Boolean) -> Unit
) {
    fun publish(job: Job, dir: File, produced: List<File>) {
        MediaCatalog.load(context)
        val previous = MediaCatalog.items.value.filter { it.jobId == job.id }
        val checkpoint = JobQueue.jobs.value.firstOrNull { it.id == job.id }?.pendingOutputs.orEmpty()
        val present = produced.map { it.relativeTo(dir).invariantSeparatorsPath }.toSet()
        val missing = checkpoint.any { path -> path !in present && !PublicationRecovery.published(previous, path) }
        val tree = Prefs.treeUri(context)
        stage(job, R.string.stage_saving)
        val saveStarted = System.nanoTime()
        notify(context.getString(R.string.stage_saving), produced.firstOrNull()?.name ?: job.title, 100, true)
        var lastUri: String? = previous.lastOrNull()?.uri ?: job.mediaUri
        var totalBytes = previous.sumOf { it.bytes }.coerceAtLeast(job.bytes)
        var saved = 0
        for (file in produced) {
            if (!active(job)) return
            val path = file.relativeTo(dir).invariantSeparatorsPath
            if (PublicationRecovery.published(previous, path)) {
                saved++
                continue
            }
            val uri = if (tree.isNotEmpty()) copyToTree(tree, file) else MediaSaver.publish(context, file, job.kind)
            if (uri != null) {
                lastUri = uri.toString()
                totalBytes += file.length()
                saved++
                // Persist each output before deleting its recoverable staging file.
                MediaCatalog.record(
                    context, job, uri.toString(), file.name, file.length(),
                    MediaSaver.guessMime(file, job.kind), path
                )
                runCatching { file.delete() }
            }
        }
        Diag.add("timing", "job ${job.id.take(8)} saving=${(System.nanoTime() - saveStarted) / 1_000_000}ms")
        val allSaved = !missing && saved == produced.size && (produced.isNotEmpty() || previous.isNotEmpty())
        JobQueue.update(job.id) {
            if (it.status != JobStatus.RUNNING) it else it.copy(
                status = if (allSaved) JobStatus.DONE else JobStatus.FAILED,
                savePending = !allSaved,
                pendingOutputs = if (allSaved) emptyList() else it.pendingOutputs,
                progress = if (allSaved) 100f else it.progress,
                mediaUri = lastUri,
                bytes = totalBytes,
                finishedAt = System.currentTimeMillis(),
                eta = "", speed = "",
                error = if (allSaved) null else if (missing) {
                    "Staged output is missing; saved files were kept. Restore app storage before retrying."
                } else {
                    "Saved $saved of ${produced.size} files; unsaved files remain in app storage"
                },
                displayName = if (tree.isNotEmpty()) Prefs.destinationLabel(context) else "Gallery / MediaGrabber"
            )
        }
        if (allSaved) dir.deleteRecursively()
        notifyDone(job.title, if (allSaved) "Download saved" else "Could not save every file", allSaved)
        JobQueue.saveAsync(context)
    }

    private fun copyToTree(treeUri: String, file: File): Uri? {
        val tree = android.net.Uri.parse(treeUri)
        val root = runCatching {
            android.provider.DocumentsContract.buildDocumentUriUsingTree(
                tree,
                android.provider.DocumentsContract.getTreeDocumentId(tree)
            )
        }.getOrNull() ?: return null
        val mime = MediaSaver.guessMime(file) ?: "application/octet-stream"
        val doc = runCatching {
            android.provider.DocumentsContract.createDocument(context.contentResolver, root, mime, file.name)
        }.getOrNull() ?: return null
        val wrote = runCatching {
            val out = context.contentResolver.openOutputStream(doc) ?: error("Unable to open destination")
            out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
        }.isSuccess
        if (!wrote) {
            runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, doc) }
            return null
        }
        return doc
    }
}
