package com.mediahub.grabber

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.mediahub.grabber.databinding.ItemJobBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class JobAdapter(
    private val onOpen: (Job) -> Unit,
    private val onCancel: (Job) -> Unit,
    private val onPause: (Job) -> Unit = {},
    private val onResume: (Job) -> Unit = {},
    private val onManage: (Job) -> Unit = {},
    private val onRetry: (Job) -> Unit = {},
    private val onSelect: (Job) -> Unit = {}
) : ListAdapter<Job, JobAdapter.VH>(DIFF) {
    companion object {
        private val PROGRESS = Any()
        private val DIFF = object : DiffUtil.ItemCallback<Job>() {
            override fun areItemsTheSame(old: Job, new: Job) = old.id == new.id
            override fun areContentsTheSame(old: Job, new: Job) = old == new
            override fun getChangePayload(old: Job, new: Job): Any? =
                if (old.copy(progress = new.progress, eta = new.eta, speed = new.speed) == new) PROGRESS else null
        }
    }

    private val thumbScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var selectionMode = false
    var selection: Set<String> = emptySet()
    fun selection(mode: Boolean, ids: Set<String>) {
        if (selectionMode == mode && selection == ids) return
        selectionMode = mode; selection = ids; notifyDataSetChanged()
    }
    fun submit(list: List<Job>, onCommitted: Runnable? = null) {
        submitList(list, onCommitted)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemJobBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(getItem(position))
    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it === PROGRESS }) holder.bindProgress(getItem(position))
        else holder.bind(getItem(position))
    }

    inner class VH(private val b: ItemJobBinding) : RecyclerView.ViewHolder(b.root) {
        fun bindProgress(job: Job) {
            b.badge.text = "${job.progress.toInt()}%" + if (job.favorite) " ★" else ""
            b.progress.progress = job.progress.toInt()
            val parts = listOfNotNull(
                job.speed.takeIf { it.isNotBlank() },
                job.eta.takeIf { it.isNotBlank() }?.let { "ETA $it" }
            )
            b.detail.visibility = if (parts.isEmpty()) View.GONE else View.VISIBLE
            b.detail.text = parts.joinToString(" · ")
        }

        fun bind(job: Job) {
            b.root.isActivated = job.id in selection
            val thumbUrl = job.thumbnail?.takeIf { it.isNotBlank() }
            b.cardBackdrop.tag = thumbUrl
            if (thumbUrl == null) {
                b.cardBackdrop.setImageDrawable(null)
                b.cardBackdrop.visibility = View.GONE
                b.cardScrim.visibility = View.GONE
            } else {
                thumbScope.launch {
                    val bmp = Thumbs.loadBlurred(thumbUrl)
                    if (b.cardBackdrop.tag == thumbUrl && bmp != null) {
                        b.cardBackdrop.setImageBitmap(bmp)
                        b.cardBackdrop.visibility = View.VISIBLE
                        b.cardScrim.visibility = View.VISIBLE
                    }
                }
            }
            b.title.text = (if (selectionMode) (if (job.id in selection) "☑ " else "☐ ") else "") + job.title
            b.root.contentDescription = if (selectionMode) b.title.text else null
            val source = job.uploader.ifEmpty { job.url.take(48) }
            val clipNote = if (job.clipRange.isNotBlank()) " · ${job.clipRange}" else ""
            b.subtitle.text = "$source\n${job.qualityLabel}$clipNote"

            val (badge, color) = when (job.status) {
                JobStatus.QUEUED -> "Queued" to 0xFF94A3B8
                JobStatus.RUNNING -> "${job.progress.toInt()}%" to 0xFF38BDF8
                JobStatus.PAUSED -> "Paused ${job.progress.toInt()}%" to 0xFFFBBF24
                JobStatus.DONE -> "Done" to 0xFF34D399
                JobStatus.FAILED -> "Failed" to 0xFFFB7185
                JobStatus.CANCELED -> "Canceled" to 0xFF94A3B8
            }
            b.badge.text = if (job.favorite) "$badge ★" else badge
            b.badge.setTextColor(color.toInt())

            b.progress.visibility = if (job.status == JobStatus.RUNNING || job.status == JobStatus.PAUSED) View.VISIBLE else View.GONE
            b.progress.progress = job.progress.toInt()

            b.detail.visibility = when (job.status) {
                JobStatus.RUNNING -> if (job.eta.isNotEmpty() || job.speed.isNotEmpty()) View.VISIBLE else View.GONE
                JobStatus.PAUSED, JobStatus.DONE, JobStatus.FAILED -> View.VISIBLE
                else -> View.GONE
            }
            b.detail.text = when (job.status) {
                JobStatus.RUNNING -> listOfNotNull(job.speed.takeIf { it.isNotBlank() }, job.eta.takeIf { it.isNotBlank() }?.let { "ETA $it" }).joinToString(" · ")
                JobStatus.PAUSED -> "Paused · tap Resume to continue"
                JobStatus.DONE -> "Saved · ${human(job.bytes)}" +
                    (if (job.displayName.isNotEmpty()) "\n${job.displayName}" else "") +
                    (job.warning?.let { "\n$it" } ?: "")
                JobStatus.FAILED -> (job.error ?: "failed").take(90)
                else -> ""
            }

            val isRunningOrQueued = job.status == JobStatus.RUNNING || job.status == JobStatus.QUEUED
            val isPaused = job.status == JobStatus.PAUSED

            b.btnPause.visibility = if (isRunningOrQueued) View.VISIBLE else View.GONE
            b.btnPause.setOnClickListener { onPause(job) }

            b.btnResume.visibility = if ((isPaused || job.status == JobStatus.FAILED) && !selectionMode) View.VISIBLE else View.GONE
            b.btnResume.setText(if (job.status == JobStatus.FAILED) R.string.retry_download else R.string.action_resume)
            b.btnResume.setOnClickListener { if (job.status == JobStatus.FAILED) onRetry(job) else onResume(job) }

            b.btnManage.visibility = if (job.isFinished) View.VISIBLE else View.GONE
            b.btnManage.setOnClickListener { onManage(job) }
            b.btnCancel.visibility = if (isRunningOrQueued || isPaused) View.VISIBLE else View.GONE
            b.btnCancel.setOnClickListener { onCancel(job) }

            listOf(b.btnPause, b.btnManage, b.btnCancel).forEach { if (selectionMode) it.visibility = View.GONE }
            b.root.setOnLongClickListener { onSelect(job); true }
            b.root.setOnClickListener { if (selectionMode) onSelect(job) else if (job.status == JobStatus.DONE) onOpen(job) }
            b.play.visibility = if (job.status == JobStatus.DONE && !selectionMode) View.VISIBLE else View.GONE
            b.play.setOnClickListener { onOpen(job) }
        }
    }
}
