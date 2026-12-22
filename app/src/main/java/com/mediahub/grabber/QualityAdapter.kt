package com.mediahub.grabber

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.mediahub.grabber.databinding.ItemQualityBinding

/**
 * Quality list: every row is a real, selectable stream. The chosen row is
 * highlighted and the Download button at the bottom of the screen acts on it.
 */
class QualityAdapter(
    private val onClick: (Int) -> Unit
) : RecyclerView.Adapter<QualityAdapter.VH>() {

    private var rows: List<FormatRow> = emptyList()
    var selected: Int = 0
        private set

    fun submit(list: List<FormatRow>, preserveSelection: Boolean = true) {
        val previous = if (preserveSelection) selectedRow() else null
        val restored = QualitySelection.restore(previous, list)
        rows = restored.first
        selected = restored.second
        notifyDataSetChanged()
    }

    fun selectedRow(): FormatRow? = rows.getOrNull(selected)

    /** Restore a user choice after Activity recreation without relying on a row index. */
    fun selectByIdentity(kind: Kind, formatId: String, label: String) {
        val exact = rows.indexOfFirst { it.kind == kind && it.formatId == formatId }
        val pos = if (exact >= 0) exact else rows.indexOfFirst { it.kind == kind && it.label == label }
        if (pos >= 0) {
            selected = pos
            notifyDataSetChanged()
        }
    }

    private fun select(pos: Int) {
        val old = selected
        selected = pos
        notifyItemChanged(old)
        notifyItemChanged(pos)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemQualityBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = rows.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(rows[position], position == selected) {
            select(position)
            onClick(position)
        }
    }

    inner class VH(private val b: ItemQualityBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(row: FormatRow, isSelected: Boolean, onTap: () -> Unit) {
            val ctx = b.root.context
            b.label.text = row.label
            b.sub.text = row.sub
            b.size.text = if (row.size > 0) (if (row.estimated) "≈" else "") + human(row.size) else "size unknown"
            b.tag.text = if (row.kind == Kind.IMAGE) ctx.getString(R.string.photos_tab) else if (row.kind == Kind.AUDIO) (if (row.audioFormat == "mp3") "MP3" else ctx.getString(R.string.gallery_audio)) else if (row.progressive) ctx.getString(R.string.next_q_video_audio) else ctx.getString(R.string.next_q_video_only)

            b.radio.setImageResource(
                if (isSelected) R.drawable.ic_radio_on else R.drawable.ic_radio_off
            )
            b.card.background = ContextCompat.getDrawable(
                ctx, if (isSelected) R.drawable.bg_card_selected else R.drawable.bg_card
            )
            b.label.setTextColor(
                ContextCompat.getColor(ctx, if (isSelected) R.color.accent2 else R.color.text)
            )
            b.root.setOnClickListener { onTap() }
            b.radio.setOnClickListener { onTap() }
        }
    }
}
