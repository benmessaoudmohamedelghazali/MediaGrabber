package com.mediahub.grabber

import com.mediahub.grabber.data.downloads.DownloadRepositories

import android.app.Activity
import android.app.PendingIntent
import android.app.RecoverableSecurityException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Exact catalog URIs only. Records survive denied consent, inaccessible storage and deletion errors. */
class MediaActions(private val host: AppCompatActivity, state: Bundle?) {
    private var pending = state?.getStringArrayList("deleteCatalogIds")?.toMutableList() ?: mutableListOf()
    private var busy = false
    private var batchMode = state?.getBoolean("deleteBatchMode", false) ?: false
    private var batchPromptLaunched = state?.getBoolean("deleteBatchPrompt", false) ?: false
    private var afterBatch: (() -> Unit)? = null
    private val asked = state?.getStringArrayList("deleteAsked")?.toMutableSet() ?: mutableSetOf()
    private val consent = host.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            if (batchMode) continueBatchDeletion() else continueDeletion()
        } else if (batchMode) {
            finishBatchCancelled()
        } else {
            pending.clear(); busy = false; toast(R.string.delete_denied)
        }
    }
    fun save(state: Bundle) {
        state.putStringArrayList("deleteCatalogIds", ArrayList(pending))
        state.putStringArrayList("deleteAsked", ArrayList(asked))
        state.putBoolean("deleteBatchMode", batchMode)
        state.putBoolean("deleteBatchPrompt", batchPromptLaunched)
    }
    fun history(job: Job) {
        if (!job.isFinished || busy) return
        host.lifecycleScope.launch {
            try { withContext(Dispatchers.IO) { MediaCatalog.backfill(host, DownloadRepositories.queue.jobs.value) } }
            catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; toast(R.string.catalog_failed); return@launch }
            val entries = MediaCatalog.items.value.filter { it.jobId == job.id }
            val favorite = host.getString(if (job.favorite) R.string.favorite_remove else R.string.favorite_add)
            val choices = if (entries.isEmpty()) arrayOf(host.getString(R.string.history_remove), favorite) else
                arrayOf(host.getString(R.string.history_remove), host.getString(R.string.media_delete), favorite)
            MaterialAlertDialogBuilder(host).setTitle(job.title).setItems(choices) { _, which ->
                if (which == 0) host.lifecycleScope.launch(Dispatchers.IO) { DownloadRepositories.queue.removeHistory(job.id) }
                else if (which == choices.lastIndex) host.lifecycleScope.launch {
                    runCatching { withContext(Dispatchers.IO) {
                        DownloadRepositories.queue.update(job.id) { it.copy(favorite = !job.favorite) }
                        entries.filter { it.favorite == job.favorite }.forEach { MediaCatalog.favorite(host, it.id) }
                    } }.onFailure { toast(R.string.catalog_failed) }
                }
                else confirm(entries)
            }.show()
        }
    }
    fun menu(item: SavedMedia) {
        val options = arrayOf(host.getString(R.string.action_play), host.getString(R.string.media_share),
            host.getString(if (item.favorite) R.string.favorite_remove else R.string.favorite_add),
            host.getString(R.string.media_details), host.getString(R.string.media_delete))
        MaterialAlertDialogBuilder(host).setTitle(item.title).setItems(options) { _, which ->
            when (which) {
                0 -> open(item)
                1 -> runCatching {
                    host.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = item.mime; putExtra(Intent.EXTRA_STREAM, Uri.parse(item.uri))
                        clipData = android.content.ClipData.newRawUri("media", Uri.parse(item.uri))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, host.getString(R.string.media_share)))
                }.onFailure { toast(R.string.media_unavailable) }
                2 -> host.lifecycleScope.launch {
                    runCatching { withContext(Dispatchers.IO) { MediaCatalog.favorite(host, item.id) } }
                        .onFailure { toast(R.string.catalog_failed) }
                }
                3 -> MaterialAlertDialogBuilder(host).setTitle(R.string.media_details)
                    .setMessage("${item.name}\n${item.mime}\n${human(item.bytes)}\n${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(item.savedAt))}")
                    .setPositiveButton(android.R.string.ok, null).show()
                4 -> confirm(listOf(item))
            }
        }.show()
    }
    fun open(item: SavedMedia) {
        runCatching {
            host.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(item.uri), item.mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        }.onFailure { toast(R.string.media_unavailable) }
    }
    fun share(items: List<SavedMedia>) {
        if (items.isEmpty()) return
        // Resolve only catalog-owned IDs, never arbitrary supplied device URIs.
        val ids = items.map { it.id }.toSet()
        val entries = MediaCatalog.items.value.filter { it.id in ids }
        if (entries.isEmpty()) return
        val uris = ArrayList(entries.map { Uri.parse(it.uri) })
        val mime = if (entries.map { it.mime }.distinct().size == 1) entries.first().mime
            else if (entries.map { it.mime.substringBefore('/') }.distinct().size == 1) entries.first().mime.substringBefore('/') + "/*" else "*/*"
        runCatching {
            val clip = android.content.ClipData.newRawUri("media", uris.first())
            uris.drop(1).forEach { clip.addItem(android.content.ClipData.Item(it)) }
            host.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = mime; putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                clipData = clip; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, host.getString(R.string.media_share)))
        }.onFailure { toast(R.string.media_unavailable) }
    }
    fun confirm(items: List<SavedMedia>) {
        if (busy) return
        if (items.any { entry -> DownloadRepositories.queue.jobs.value.any { it.id == entry.jobId && !it.isFinished } }) {
            toast(R.string.delete_wait); return
        }
        MaterialAlertDialogBuilder(host).setTitle(R.string.media_delete)
            .setMessage(host.getString(R.string.delete_confirmation, items.size))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.media_delete) { _, _ ->
                batchMode = false
                batchPromptLaunched = false
                asked.clear(); pending = items.map { it.id }.toMutableList(); continueDeletion()
            }.show()
    }

    /**
     * Batch delete from Gallery. Deletes the selected files (never active downloads) via:
     * 1) silent MediaStore/Documents deletion for files this app owns (0 prompts on normal saved files),
     * 2) ONE `MediaStore.createDeleteRequest` for all remaining MediaStore items on Android 11+ (single prompt).
     * Catalog entries and finished queue records are removed ONLY for files confirmed deleted.
     */
    fun confirmBatch(items: List<SavedMedia>, onDone: (() -> Unit)? = null) {
        if (busy || items.isEmpty()) return
        if (items.any { entry -> DownloadRepositories.queue.jobs.value.any { it.id == entry.jobId && !it.isFinished } }) {
            toast(R.string.delete_wait)
            return
        }
        MaterialAlertDialogBuilder(host).setTitle(R.string.media_delete)
            .setMessage(host.getString(R.string.delete_confirmation, items.size))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.media_delete) { _, _ ->
                afterBatch = onDone
                batchMode = true
                batchPromptLaunched = false
                asked.clear()
                pending = items.map { it.id }.distinct().toMutableList()
                continueBatchDeletion()
            }.show()
    }

    private fun deleteSilently(item: SavedMedia): Boolean {
        val uri = Uri.parse(item.uri)
        if (uri.scheme != "content") return false
        val resolver = host.contentResolver
        return try {
            val deleted = if (DocumentsContract.isDocumentUri(host, uri)) DocumentsContract.deleteDocument(resolver, uri)
                else resolver.delete(uri, null, null) > 0
            deleted || missing(item)
        } catch (_: RecoverableSecurityException) { false }
        catch (_: SecurityException) { false }
        catch (_: java.io.FileNotFoundException) { true }
        catch (_: Exception) { false }
    }

    private suspend fun cleanupDeleted(deleted: List<SavedMedia>) {
        if (deleted.isEmpty()) return
        withContext(Dispatchers.IO) {
            val deletedIds = deleted.map { it.id }.distinct()
            val deletedUris = deleted.map { it.uri }.toSet()
            MediaCatalog.forgetDeleted(host, deletedIds)
            for (jobId in deleted.map { it.jobId }.distinct()) {
                val active = DownloadRepositories.queue.jobs.value.any { it.id == jobId && !it.isFinished }
                val rest = MediaCatalog.items.value.filter { it.jobId == jobId }
                if (rest.isEmpty()) {
                    if (!active) DownloadRepositories.queue.removeHistory(jobId)
                } else {
                    DownloadRepositories.queue.update(jobId) { j ->
                        if (j.mediaUri != null && j.mediaUri in deletedUris) j.copy(mediaUri = rest.first().uri) else j
                    }
                }
            }
        }
    }

    private fun finishBatch(doneToastRes: Int) {
        batchMode = false
        batchPromptLaunched = false
        pending.clear()
        busy = false
        toast(doneToastRes)
        val cb = afterBatch
        afterBatch = null
        cb?.invoke()
    }

    private fun finishBatchCancelled() {
        host.lifecycleScope.launch {
            val gone = withContext(Dispatchers.IO) {
                MediaCatalog.items.value.filter { it.id in pending.toSet() && missing(it) }
            }
            cleanupDeleted(gone)
            val hadDeleted = gone.isNotEmpty()
            batchMode = false
            batchPromptLaunched = false
            pending.clear()
            busy = false
            toast(if (hadDeleted) R.string.delete_complete else R.string.delete_denied)
            if (hadDeleted) {
                val cb = afterBatch
                afterBatch = null
                cb?.invoke()
            }
        }
    }

    private fun continueBatchDeletion() {
        if (busy) return
        busy = true
        host.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { MediaCatalog.load(host) }
                val idSet = pending.toSet()
                val targets = MediaCatalog.items.value.filter { it.id in idSet }
                // Never delete files belonging to active/queued/paused jobs.
                val safeTargets = targets.filter { item ->
                    DownloadRepositories.queue.jobs.value.none { it.id == item.jobId && !it.isFinished }
                }
                if (!batchPromptLaunched) {
                    val gone = mutableListOf<SavedMedia>()
                    val needConsent = mutableListOf<SavedMedia>()
                    withContext(Dispatchers.IO) {
                        for (item in safeTargets) {
                            if (missing(item) || deleteSilently(item)) gone.add(item) else needConsent.add(item)
                        }
                    }
                    cleanupDeleted(gone)
                    pending = needConsent.map { it.id }.toMutableList()
                    if (pending.isEmpty()) {
                        finishBatch(R.string.delete_complete)
                        return@launch
                    }
                    // Non-MediaStore / API 29 items fall back to the per-item recoverable-consent loop.
                    val allMsBulk = Build.VERSION.SDK_INT >= 30 && needConsent.all { it ->
                        val u = Uri.parse(it.uri)
                        u.authority == MediaStore.AUTHORITY && !DocumentsContract.isDocumentUri(host, u)
                    }
                    if (!allMsBulk) {
                        batchMode = false
                        continueDeletion()
                        return@launch
                    }
                    val uris = needConsent.map { Uri.parse(it.uri) }
                    val pi = runCatching { MediaStore.createDeleteRequest(host.contentResolver, uris) }.getOrNull()
                    if (pi == null) {
                        finishBatch(if (gone.isNotEmpty()) R.string.delete_complete else R.string.delete_failed)
                        return@launch
                    }
                    batchPromptLaunched = true
                    busy = false
                    runCatching { consent.launch(IntentSenderRequest.Builder(pi).build()) }
                        .onFailure { finishBatch(if (gone.isNotEmpty()) R.string.delete_complete else R.string.delete_failed) }
                    return@launch
                }
                // Returned from the single system delete prompt: only forget entries really gone.
                val actuallyGone = withContext(Dispatchers.IO) {
                    safeTargets.filter { it -> missing(it) }
                }
                cleanupDeleted(actuallyGone)
                finishBatch(R.string.delete_complete)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                batchMode = false; batchPromptLaunched = false; pending.clear(); busy = false
                toast(R.string.delete_failed)
            }
        }
    }
    private sealed class Result {
        object Deleted : Result()
        class Consent(val intent: PendingIntent) : Result()
        object Failed : Result()
    }
    private fun delete(item: SavedMedia): Result {
        val uri = Uri.parse(item.uri)
        if (uri.scheme != "content") return Result.Failed
        val resolver = host.contentResolver
        return try {
            val deleted = if (DocumentsContract.isDocumentUri(host, uri)) DocumentsContract.deleteDocument(resolver, uri)
                else resolver.delete(uri, null, null) > 0
            if (deleted || missing(item)) Result.Deleted
            else if (Build.VERSION.SDK_INT >= 30 && uri.authority == MediaStore.AUTHORITY)
                Result.Consent(MediaStore.createDeleteRequest(resolver, listOf(uri)))
            else Result.Failed
        } catch (e: RecoverableSecurityException) {
            Result.Consent(e.userAction.actionIntent)
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 30 && uri.authority == MediaStore.AUTHORITY) {
                runCatching<Result> { Result.Consent(MediaStore.createDeleteRequest(resolver, listOf(uri))) }.getOrDefault(Result.Failed)
            } else Result.Failed
        } catch (_: java.io.FileNotFoundException) {
            if (missing(item)) Result.Deleted else Result.Failed
        } catch (_: Exception) { Result.Failed }
    }
    private fun missing(item: SavedMedia): Boolean = try {
        host.contentResolver.query(Uri.parse(item.uri), arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { it.count == 0 } ?: false
    } catch (_: java.io.FileNotFoundException) { true }
      catch (_: Exception) { false }

    private fun continueDeletion() {
        if (busy) return
        busy = true
        host.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { MediaCatalog.load(host) }
                while (pending.isNotEmpty()) {
                    val item = MediaCatalog.items.value.firstOrNull { it.id == pending.first() }
                    if (item == null) { pending.removeAt(0); continue }
                    if (DownloadRepositories.queue.jobs.value.any { it.id == item.jobId && !it.isFinished }) {
                        pending.clear(); toast(R.string.delete_wait); return@launch
                    }
                    // A granted R+ delete request may already have removed the item.
                    val result = withContext(Dispatchers.IO) { if (missing(item)) Result.Deleted else delete(item) }
                    when (result) {
                        is Result.Consent -> {
                            if (!asked.add(item.id)) { pending.clear(); toast(R.string.delete_failed); return@launch }
                            busy = false
                            try { consent.launch(IntentSenderRequest.Builder(result.intent).build()) }
                            catch (_: Exception) { pending.clear(); toast(R.string.delete_failed) }
                            return@launch
                        }
                        Result.Failed -> { pending.clear(); toast(R.string.delete_failed); return@launch }
                        Result.Deleted -> withContext(Dispatchers.IO) {
                            MediaCatalog.forgetDeleted(host, item.id)
                            val rest = MediaCatalog.items.value.filter { it.jobId == item.jobId }
                            if (rest.isEmpty()) DownloadRepositories.queue.removeHistory(item.jobId)
                            else DownloadRepositories.queue.update(item.jobId) { it.copy(mediaUri = rest.last().uri) }
                        }
                    }
                    pending.removeAt(0)
                }
                toast(R.string.delete_complete)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                pending.clear(); toast(R.string.delete_failed)
            } finally { busy = false }
        }
    }
    private fun toast(res: Int) { Toast.makeText(host, res, Toast.LENGTH_LONG).show() }
}
