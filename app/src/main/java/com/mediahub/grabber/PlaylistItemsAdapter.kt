package com.mediahub.grabber

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.core.view.ViewCompat
import com.mediahub.grabber.databinding.ItemPlaylistBinding

/**
 * One row per playlist entry: thumbnail, position, title, duration, a tick for
 * bulk actions, and its own Download button so a single video can be grabbed
 * without leaving the playlist.
 */
class PlaylistItemsAdapter(
    private val selection: PlaylistSelection,
    private val onToggle: (Playlist.Item) -> Unit,
    private val onDownloadOne: (Playlist.Item) -> Unit,
    private val onPlayOne: (Playlist.Item) -> Unit
) : RecyclerView.Adapter<PlaylistItemsAdapter.VH>() {

    private var items: List<Playlist.Item> = emptyList()

    fun submit(list: List<Playlist.Item>) {
        items = list
        notifyDataSetChanged()
    }

    fun refresh() = notifyDataSetChanged()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemPlaylistBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

    inner class VH(private val b: ItemPlaylistBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(item: Playlist.Item) {
            b.index.text = item.index.toString()
            b.title.text = item.title
            b.sub.text = if (item.duration > 0) fmtDur(item.duration) else b.root.context.getString(R.string.playlist_length_unknown)
            b.tick.setImageResource(
                if (selection.isSelected(item)) R.drawable.ic_radio_on else R.drawable.ic_radio_off
            )
            val selected = selection.isSelected(item)
            b.root.isSelected = selected
            ViewCompat.setStateDescription(
                b.root,
                b.root.context.getString(if (selected) R.string.state_selected else R.string.state_not_selected)
            )
            b.tick.contentDescription = b.root.context.getString(
                if (selected) R.string.playlist_deselect_item else R.string.playlist_select_item
            )
            b.thumb.contentDescription = b.root.context.getString(
                R.string.playlist_play_item
            ) + ": " + item.title
            b.btnDownload.contentDescription = b.root.context.getString(
                R.string.playlist_download_item
            ) + ": " + item.title
            b.root.setBackgroundResource(
                if (selection.isSelected(item)) R.drawable.bg_card_selected else R.drawable.bg_card
            )

            b.tick.setOnClickListener { onToggle(item) }
            b.root.setOnClickListener { onToggle(item) }
            b.btnDownload.setOnClickListener { onDownloadOne(item) }
            b.thumb.setOnClickListener { onPlayOne(item) }
            b.thumbPlaceholder.visibility = View.GONE
        }
    }

    private fun fmtDur(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val r = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%d:%02d".format(m, r)
    }
}
