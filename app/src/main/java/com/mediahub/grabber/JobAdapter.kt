package com.mediahub.grabber

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.DiffUtil
import com.mediahub.grabber.databinding.ItemJobBinding

class JobAdapter(
    private val onOpen: (Job) -> Unit,
    private val onCancel: (Job) -> Unit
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
            val parts = listOfNotNull(job.speed.takeIf { it.isNotBlank() },
                job.eta.takeIf { it.isNotBlank() }?.let { "ETA $it" })
            b.detail.visibility = if (parts.isEmpty()) View.GONE else View.VISIBLE
            b.detail.text = parts.joinToString(" · ")
        }
        fun bind(job: Job) {
            b.title.text = job.title
            val source = job.uploader.ifEmpty { job.url.take(48) }
            b.subtitle.text = "$source\n${job.qualityLabel}"

            val (badge, color) = when (job.status) {
                JobStatus.QUEUED -> "Queued" to 0xFF9AA0A6
                JobStatus.RUNNING -> "${job.progress.toInt()}%" to 0xFF4F8CFF
                JobStatus.DONE -> "Done" to 0xFF39D98A
                JobStatus.FAILED -> "Failed" to 0xFFFF6B6B
                JobStatus.CANCELED -> "Canceled" to 0xFF9AA0A6
            }
            b.badge.text = badge
            b.badge.setTextColor(color.toInt())

            b.progress.visibility = if (job.status == JobStatus.RUNNING) View.VISIBLE else View.GONE
            b.progress.progress = job.progress.toInt()

            b.detail.visibility = when {
                job.status == JobStatus.RUNNING ->
                    if (job.eta.isNotEmpty() || job.speed.isNotEmpty()) View.VISIBLE else View.GONE
                job.status == JobStatus.DONE -> View.VISIBLE
                job.status == JobStatus.FAILED -> View.VISIBLE
                else -> View.GONE
            }
            b.detail.text = when (job.status) {
                JobStatus.RUNNING -> listOfNotNull(job.speed.takeIf { it.isNotBlank() }, job.eta.takeIf { it.isNotBlank() }?.let { "ETA $it" }).joinToString(" · ")
                JobStatus.DONE -> "Saved · ${human(job.bytes)}" +
                    (if (job.displayName.isNotEmpty()) "\n${job.displayName}" else "")
                JobStatus.FAILED -> (job.error ?: "failed").take(90)
                else -> ""
            }

            b.btnCancel.visibility = if (job.status == JobStatus.RUNNING || job.status == JobStatus.QUEUED) View.VISIBLE else View.GONE
            b.btnCancel.setOnClickListener { onCancel(job) }

            b.badge.text = if (job.favorite) "$badge ★" else badge
            b.root.setOnLongClickListener {
                if (job.status == JobStatus.DONE) {
                    JobQueue.update(job.id) { it.copy(favorite = !it.favorite) }
                    JobQueue.save(b.root.context)
                    true
                } else false
            }
            b.root.setOnClickListener {
                if (job.status == JobStatus.DONE) onOpen(job)
            }
            b.play.visibility = if (job.status == JobStatus.DONE) View.VISIBLE else View.GONE
            b.play.setOnClickListener { onOpen(job) }
        }
    }
}
