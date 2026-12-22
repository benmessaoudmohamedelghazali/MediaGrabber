package com.mediahub.grabber.next

import android.content.ContentResolver
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.mediahub.grabber.Job
import com.mediahub.grabber.JobStatus
import com.mediahub.grabber.Kind
import com.mediahub.grabber.QueueAction
import com.mediahub.grabber.QueueActions
import com.mediahub.grabber.R
import com.mediahub.grabber.SavedMedia
import com.mediahub.grabber.Thumbs
import com.mediahub.grabber.databinding.ItemNextJobBinding
import com.mediahub.grabber.databinding.ItemNextQueueBinding
import com.mediahub.grabber.human
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class NextJobAdapter(
    private val scope: CoroutineScope,
    private val onPrimary: (Job) -> Unit,
    private val onSecondary: (Job) -> Unit,
    private val onMore: (Job, View) -> Unit
) : ListAdapter<Job, NextJobAdapter.VH>(DIFF) {

    private var accentColor: Int = 0xFFD56C93.toInt()
    private var themeTick: Int = 0

    fun refreshPalette(accent: Int) {
        accentColor = accent
        themeTick++
        notifyDataSetChanged()
    }

    inner class VH(val b: ItemNextJobBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(job: Job) {
            val ctx = b.root.context
            val surface = NextUi.surface(ctx)
            val stroke = NextUi.stroke(ctx)
            val accent = accentColor

            b.root.background = NextUi.ripple(ctx, NextUi.rect(ctx, surface, 20f, stroke, 1f), 20f, accent)
            b.jobThumb.clipToOutline = true
            b.jobThumb.tag = job.thumbnail

            // Thumbnail / audio cover placeholder
            if (job.kind == Kind.AUDIO) {
                b.jobThumb.background = NextUi.grad(
                    ctx,
                    intArrayOf(0xFFEB6F9D.toInt(), 0xFF55307D.toInt()),
                    14f,
                    GradientDrawable.Orientation.TL_BR
                )
            } else {
                b.jobThumb.background = NextUi.rect(ctx, NextUi.raised(ctx), 14f)
            }
            b.jobThumb.setImageResource(if (job.kind == Kind.AUDIO) R.drawable.ic_music else if (job.kind == Kind.IMAGE) R.drawable.ic_nav_gallery else R.drawable.next_ic_video)
            b.jobThumb.scaleType = ImageView.ScaleType.CENTER_INSIDE
            val iconPad = NextUi.pxInt(ctx, 16f)
            b.jobThumb.setPadding(iconPad, iconPad, iconPad, iconPad)
            NextUi.tint(b.jobThumb, if (job.kind == Kind.AUDIO) android.graphics.Color.WHITE else NextUi.muted(ctx))

            val thumbUrl = job.thumbnail?.takeIf { it.isNotBlank() }
            if (thumbUrl != null) {
                scope.launch {
                    val bmp = runCatching { Thumbs.load(thumbUrl, 280) }.getOrNull()
                    if (bmp != null && b.jobThumb.tag == thumbUrl) {
                        b.jobThumb.setImageBitmap(bmp)
                        b.jobThumb.scaleType = ImageView.ScaleType.CENTER_CROP
                        b.jobThumb.setPadding(0, 0, 0, 0)
                        NextUi.untint(b.jobThumb)
                    }
                }
            }

            b.jobTitle.text = job.title.ifBlank { job.url }
            b.jobDetail.text = when (job.status) {
                JobStatus.RUNNING -> listOfNotNull(
                    NextUi.shortSpeedText(job.speed).takeIf { it.isNotBlank() },
                    job.bytes.takeIf { it > 0L }?.let { human(it) },
                    job.eta.takeIf { it.isNotBlank() }?.let { "ETA $it" }
                ).ifEmpty { listOf(job.qualityLabel.ifBlank { job.uploader }) }.joinToString(" · ")
                JobStatus.PAUSED -> buildString {
                    append(ctx.getString(R.string.next_status_paused))
                    if (job.bytes > 0L) append(" · ").append(human(job.bytes))
                }
                JobStatus.QUEUED -> buildString {
                    append(ctx.getString(R.string.next_status_queued))
                    if (job.qualityLabel.isNotBlank()) append(" · ").append(job.qualityLabel)
                }
                JobStatus.DONE -> buildString {
                    if (job.bytes > 0L) append(human(job.bytes)) else append(job.uploader)
                    if (job.qualityLabel.isNotBlank()) append(" · ").append(job.qualityLabel)
                }
                JobStatus.FAILED -> job.error?.take(90)?.takeIf { it.isNotBlank() } ?: job.qualityLabel
                JobStatus.CANCELED -> ctx.getString(R.string.action_cancel)
            }

            val showProgress = job.status == JobStatus.RUNNING || job.status == JobStatus.PAUSED
            b.jobProgressRow.visibility = if (showProgress) View.VISIBLE else View.GONE
            if (showProgress) {
                val pct = job.progress.coerceIn(0f, 100f)
                b.jobProgressBar.background = NextUi.rect(ctx, NextUi.blend(surface, accentColor, 0.22f), 3f)
                b.jobProgressFill.background = NextUi.rect(ctx, accentColor, 3f)
                val lp = b.jobProgressFill.layoutParams as LinearLayout.LayoutParams
                lp.weight = pct * 10f
                b.jobProgressFill.layoutParams = lp
                b.jobPercent.text = "${pct.toInt()}%"
            }

            when (job.status) {
                JobStatus.RUNNING -> {
                    bindButton(b.btnJobPrimary, b.btnJobPrimaryIcon, b.btnJobPrimaryLabel, R.string.action_pause, R.drawable.next_ic_pause, accent, surface)
                    bindButton(b.btnJobSecondary, b.btnJobSecondaryIcon, b.btnJobSecondaryLabel, R.string.action_cancel, R.drawable.next_ic_close, accent, surface)
                    b.btnJobSecondary.visibility = View.VISIBLE
                }
                JobStatus.PAUSED -> {
                    bindButton(b.btnJobPrimary, b.btnJobPrimaryIcon, b.btnJobPrimaryLabel, R.string.action_resume, R.drawable.next_ic_play, accent, surface)
                    bindButton(b.btnJobSecondary, b.btnJobSecondaryIcon, b.btnJobSecondaryLabel, R.string.action_cancel, R.drawable.next_ic_close, accent, surface)
                    b.btnJobSecondary.visibility = View.VISIBLE
                }
                JobStatus.QUEUED -> {
                    bindButton(b.btnJobPrimary, b.btnJobPrimaryIcon, b.btnJobPrimaryLabel, R.string.action_pause, R.drawable.next_ic_pause, accent, surface)
                    bindButton(b.btnJobSecondary, b.btnJobSecondaryIcon, b.btnJobSecondaryLabel, R.string.action_cancel, R.drawable.next_ic_close, accent, surface)
                    b.btnJobSecondary.visibility = View.VISIBLE
                }
                JobStatus.DONE -> {
                    bindButton(b.btnJobPrimary, b.btnJobPrimaryIcon, b.btnJobPrimaryLabel, R.string.next_open_file, R.drawable.next_ic_open_in_new, accent, surface)
                    bindButton(b.btnJobSecondary, b.btnJobSecondaryIcon, b.btnJobSecondaryLabel, R.string.next_remove, R.drawable.next_ic_close, accent, surface)
                    b.btnJobSecondary.visibility = View.VISIBLE
                }
                JobStatus.FAILED -> {
                    bindButton(b.btnJobPrimary, b.btnJobPrimaryIcon, b.btnJobPrimaryLabel, R.string.retry_download, R.drawable.next_ic_reload, accent, surface)
                    bindButton(b.btnJobSecondary, b.btnJobSecondaryIcon, b.btnJobSecondaryLabel, R.string.next_remove, R.drawable.next_ic_close, accent, surface)
                    b.btnJobSecondary.visibility = View.VISIBLE
                }
                JobStatus.CANCELED -> {
                    bindButton(b.btnJobPrimary, b.btnJobPrimaryIcon, b.btnJobPrimaryLabel, R.string.next_continue, R.drawable.next_ic_play, accent, surface)
                    bindButton(b.btnJobSecondary, b.btnJobSecondaryIcon, b.btnJobSecondaryLabel, R.string.next_remove, R.drawable.next_ic_close, accent, surface)
                    b.btnJobSecondary.visibility = View.VISIBLE
                }
            }

            b.btnJobPrimary.setOnClickListener { onPrimary(job) }
            b.btnJobSecondary.setOnClickListener { onSecondary(job) }
            b.btnJobMore.setOnClickListener { v -> onMore(job, v) }
            b.root.setOnClickListener {
                if (job.status == JobStatus.DONE) onPrimary(job)
            }
        }

        private fun bindButton(
            container: LinearLayout,
            icon: ImageView,
            label: TextView,
            labelRes: Int,
            iconRes: Int,
            accent: Int,
            surface: Int
        ) {
            val ctx = container.context
            container.background = NextUi.ripple(ctx, NextUi.rect(ctx, NextUi.raised(ctx), 20f), 20f, accent)
            icon.setImageResource(iconRes)
            NextUi.tint(icon, NextUi.text(ctx))
            label.text = ctx.getString(labelRes)
            label.setTextColor(NextUi.text(ctx))
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemNextJobBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(getItem(position))

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Job>() {
            override fun areItemsTheSame(oldItem: Job, newItem: Job) = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: Job, newItem: Job) = oldItem == newItem
        }
    }
}

internal class NextQueueAdapter(
    private val onCancel: (Job) -> Unit
) : RecyclerView.Adapter<NextQueueAdapter.QVH>() {
    private val items = mutableListOf<Job>()

    fun submit(list: List<Job>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    inner class QVH(val b: ItemNextQueueBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): QVH =
        QVH(ItemNextQueueBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: QVH, position: Int) {
        val job = items[position]
        val ctx = holder.b.root.context
        holder.b.root.background = NextUi.ripple(
            ctx,
            NextUi.rect(ctx, NextUi.raised(ctx), 14f),
            14f,
            NextUi.muted(ctx)
        )
        holder.b.qTitle.text = job.title.ifBlank { job.url }
        holder.b.qStatus.text = ctx.getString(R.string.next_status_queued)
        holder.b.qStatus.setTextColor(NextUi.muted(ctx))
        NextUi.tint(holder.b.qAction, NextUi.muted(ctx))
        holder.b.qAction.setOnClickListener { onCancel(job) }
        holder.b.root.setOnClickListener { onCancel(job) }
    }

    override fun getItemCount(): Int = items.size
}

internal class NextGalleryAdapter(
    private val scope: CoroutineScope,
    private val resolver: ContentResolver,
    private val onOpen: (SavedMedia) -> Unit,
    private val onFav: (SavedMedia) -> Unit,
    private val onMore: (SavedMedia, View) -> Unit,
    private val onLongPress: (SavedMedia) -> Unit = {},
    private val onToggleSelect: (SavedMedia) -> Unit = {}
) : ListAdapter<SavedMedia, NextGalleryAdapter.MVH>(MEDIA_DIFF) {

    var gridMode: Boolean = true
    var accentColor: Int = 0xFFD56C93.toInt()
    var selectionMode: Boolean = false
        private set
    private val selectedIds = HashSet<String>()

    fun updateSelection(active: Boolean, ids: Set<String>) {
        val changed = selectionMode != active || selectedIds != ids
        selectionMode = active
        selectedIds.clear()
        selectedIds.addAll(ids)
        if (changed) notifyDataSetChanged()
    }

    fun refreshPalette(accent: Int) {
        accentColor = accent
        notifyDataSetChanged()
    }

    class MVH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val thumb: ImageView = itemView.findViewById(R.id.mThumb)
        val title: TextView = itemView.findViewById(R.id.mTitle)
        val sub: TextView = itemView.findViewById(R.id.mSub)
        val fav: ImageView? = itemView.findViewById(R.id.mFav)
        val more: ImageView = itemView.findViewById(R.id.btnMediaMore)
        val selBadge: TextView? = itemView.findViewById(R.id.mSelBadge)
        val selScrim: View? = itemView.findViewById(R.id.mSelScrim)
    }

    override fun getItemViewType(position: Int): Int = if (gridMode) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MVH {
        val ctx = parent.context
        val layout = if (viewType == 0) R.layout.item_next_media_grid else R.layout.item_next_media_list
        val v = LayoutInflater.from(ctx).inflate(layout, parent, false)
        return MVH(v)
    }

    override fun onBindViewHolder(h: MVH, position: Int) {
        val m = getItem(position)
        val ctx = h.itemView.context
        val surface = NextUi.surface(ctx)

        h.itemView.background = NextUi.ripple(
            ctx,
            NextUi.rect(ctx, surface, 18f, NextUi.stroke(ctx), 1f),
            18f,
            accentColor
        )
        h.itemView.clipToOutline = true

        // Card outline clips grid thumbs; in list mode also round the standalone thumb box.
        h.thumb.background = NextUi.rect(ctx, NextUi.raised(ctx), if (gridMode) 0f else 12f)
        h.thumb.clipToOutline = !gridMode
        h.thumb.tag = m.id
        h.thumb.scaleType = ImageView.ScaleType.CENTER_INSIDE
        val iconPad = NextUi.pxInt(ctx, if (gridMode) 30f else 14f)
        h.thumb.setPadding(iconPad, iconPad, iconPad, iconPad)
        if (m.audio) {
            h.thumb.background = NextUi.grad(
                ctx,
                intArrayOf(0xFFEB6F9D.toInt(), 0xFF5A2D82.toInt()),
                if (gridMode) 0f else 12f,
                GradientDrawable.Orientation.TL_BR
            )
            h.thumb.setImageResource(R.drawable.ic_music)
            NextUi.tint(h.thumb, android.graphics.Color.WHITE)
        } else {
            h.thumb.setImageResource(if (m.image) R.drawable.ic_nav_gallery else R.drawable.next_ic_video)
            NextUi.tint(h.thumb, NextUi.muted(ctx))
        }

        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching {
                    resolver.loadThumbnail(Uri.parse(m.uri), Size(320, 240), null)
                }.getOrNull()
            }
            if (bmp != null && h.thumb.tag == m.id) {
                h.thumb.background = NextUi.rect(ctx, surface, if (gridMode) 0f else 12f)
                h.thumb.clipToOutline = true
                h.thumb.setPadding(0, 0, 0, 0)
                h.thumb.scaleType = ImageView.ScaleType.CENTER_CROP
                h.thumb.setImageBitmap(bmp)
                NextUi.untint(h.thumb)
            }
        }

        h.title.text = m.title.ifBlank { m.name }
        val typeLabel = ctx.getString(
            when {
                m.audio -> R.string.gallery_audio
                m.image -> R.string.photos_tab
                else -> R.string.tab_video
            }
        )
        h.sub.text = "${human(m.bytes)} · $typeLabel"
        h.sub.setTextColor(NextUi.muted(ctx))

        h.fav?.let { fav ->
            fav.visibility = View.VISIBLE
            NextUi.tint(fav, if (m.favorite) accentColor else NextUi.muted(ctx))
            fav.setOnClickListener { onFav(m) }
        }
        NextUi.tint(h.more, NextUi.muted(ctx))
        h.more.setOnClickListener { v -> onMore(m, v) }

        val isSelected = selectionMode && m.id in selectedIds
        val cardStroke = NextUi.rect(
            ctx,
            surface,
            18f,
            if (isSelected) accentColor else NextUi.stroke(ctx),
            if (isSelected) 2.4f else 1f
        )
        h.itemView.background = NextUi.ripple(ctx, cardStroke, 18f, accentColor)
        h.selScrim?.visibility = if (isSelected) View.VISIBLE else View.GONE
        h.selBadge?.let { badge ->
            badge.visibility = if (selectionMode) View.VISIBLE else View.GONE
            if (selectionMode) {
                badge.text = if (isSelected) "✓" else ""
                badge.background = NextUi.circle(
                    ctx,
                    if (isSelected) accentColor else 0x99000000.toInt(),
                    if (isSelected) null else android.graphics.Color.WHITE,
                    1.4f
                )
            }
        }
        h.more.visibility = if (selectionMode) View.INVISIBLE else View.VISIBLE
        h.itemView.setOnClickListener { if (selectionMode) onToggleSelect(m) else onOpen(m) }
        h.itemView.setOnLongClickListener {
            if (selectionMode) onToggleSelect(m) else onLongPress(m)
            true
        }
    }

    companion object {
        private val MEDIA_DIFF = object : DiffUtil.ItemCallback<SavedMedia>() {
            override fun areItemsTheSame(oldItem: SavedMedia, newItem: SavedMedia) = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: SavedMedia, newItem: SavedMedia) = oldItem == newItem
        }
    }
}
