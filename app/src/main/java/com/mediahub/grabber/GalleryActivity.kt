package com.mediahub.grabber

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mediahub.grabber.ui.LiquidGlass
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.DateFormat
import java.util.Date

/** Only our catalog, never a scan of the user's unrelated photos, music or videos. */
class GalleryActivity : AppCompatActivity() {
    private val selection = MediaSelection()
    private var selecting = false
    private lateinit var selectionBar: com.mediahub.grabber.ui.SelectionBar
    private var tabSwipe: com.mediahub.grabber.ui.TabSwipe? = null
    private var createdNightMode = 0
    private var createdPaletteKey = ""
    private var accentListener: ((Int, Int) -> Unit)? = null
    private val navTabs = mutableListOf<TextView>()
    private val selectionBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { clearSelection() }
    }
    private lateinit var actions: MediaActions
    private lateinit var adapter: GalleryAdapter
    private lateinit var list: RecyclerView
    private lateinit var summary: TextView
    private lateinit var empty: LinearLayout
    private lateinit var layoutButton: TextView
    private val prefs by lazy { getSharedPreferences("gallery", Context.MODE_PRIVATE) }
    private var type = "all"
    private var sort = "newest"
    private var grid = true
    private var search = ""
    private var renderJob: kotlinx.coroutines.Job? = null
    private val filterButtons = mutableMapOf<String, TextView>()
    private val images = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val imageSlots = Semaphore(3)
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun text(label: String, size: Float = 14f, muted: Boolean = false) = TextView(this).apply {
        text = label; textSize = size; setTextColor(getColor(if (muted) R.color.muted else R.color.text))
    }
    private fun button(label: String, click: () -> Unit) = text(label).apply {
        gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(12), dp(8), dp(12), dp(8))
        setBackgroundResource(R.drawable.bg_pill); isFocusable = true; setOnClickListener { click() }
        LiquidGlass.attachCardRipple(this, 12f)
        LiquidGlass.attachPressSpring(this)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createdNightMode = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        createdPaletteKey = PalettePrefs.selected(this).key
        if (AppColors.isNight() != AppColors.isNightMode(this)) AppColors.init(applicationContext)
        actions = MediaActions(this, savedInstanceState)
        selecting = savedInstanceState?.getBoolean("selecting") ?: false
        selection.all(savedInstanceState?.getStringArrayList("selection").orEmpty())
        onBackPressedDispatcher.addCallback(this, selectionBack)
        type = prefs.getString("type", "all") ?: "all"
        sort = prefs.getString("sort", "newest") ?: "newest"
        grid = prefs.getBoolean("grid", true)
        search = savedInstanceState?.getString("search").orEmpty()

        // Root is a FrameLayout: content scrolls above the nav, the nav owns the bottom edge (V2).
        // Nothing is ever drawn under the bar — content is inset by nav_reserve, the nav is
        // anchored to the bottom as the single owner of the safe area.
        val root = FrameLayout(this).apply { setBackgroundColor(getColor(R.color.bg)) }
        val auroraBackdrop = View(this).apply { setBackgroundResource(R.drawable.bg_aurora_backdrop) }
        root.addView(auroraBackdrop, FrameLayout.LayoutParams(-1, -1))
        setContentView(root); LiquidGlass.enableEdgeToEdge(this, root)
        LiquidGlass.applyBackdropBlur(auroraBackdrop, 24f)

        tabSwipe = com.mediahub.grabber.ui.TabSwipe(root, { !selecting }) { step, _, _ -> navigate(TabNavigation.next(3, step)) }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Clear the bottom nav so the last grid row is never hidden behind it (V2).
            setPadding(dp(16), dp(8), dp(16), dp(88))
        }
        root.addView(content, FrameLayout.LayoutParams(-1, -1).apply { gravity = Gravity.TOP })

        // ---- Header (V11): baseline-aligned title, equal touch_min icon buttons, centred glyphs ----
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(text(getString(R.string.gallery_title), 25f).apply {
            setTypeface(null, 1)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(button("") { startActivity(android.content.Intent(this, SettingsActivity::class.java)) }.apply {
            contentDescription = getString(R.string.nav_settings)
            setBackgroundResource(R.drawable.bg_glass_card)
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_nav_settings, 0, 0, 0)
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        content.addView(top)
        summary = text("", 12f, true).apply { visibility = View.GONE }
        content.addView(summary)

        val searchView = EditText(this).apply {
            hint = getString(R.string.gallery_search); setTextColor(getColor(R.color.text)); setHintTextColor(getColor(R.color.muted))
            setSingleLine(); background = null; setPadding(dp(8), dp(8), dp(14), dp(8))
            setText(search)
        }
        val searchWrap = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.bg_input)
            setPadding(dp(12), 0, 0, 0)
        }
        searchWrap.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.muted))
            contentDescription = null
        }, LinearLayout.LayoutParams(dp(22), dp(22)))
        searchWrap.addView(searchView, LinearLayout.LayoutParams(0, -1, 1f))
        content.addView(searchWrap, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(12) })
        searchView.doAfterTextChanged { clearSelection(); search = it?.toString().orEmpty(); render(160) }

        // ---- Filter chips (V6): edge-to-edge scroll with clipToPadding + edge fades ----
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; isFillViewport = true; clipToPadding = false
            setPadding(0, 0, 0, 0)
        }
        val filters = LinearLayout(this)
        listOf("all" to R.string.gallery_all, "video" to R.string.gallery_video, "audio" to R.string.gallery_audio,
            "image" to R.string.photos_tab, "favorites" to R.string.gallery_favorites).forEach { (key, res) ->
            val btn = button(getString(res)) { clearSelection(); type = key; remember(); render() }
            filterButtons[key] = btn
            filters.addView(btn, LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(6) })
        }
        scroll.addView(filters)
        val filterWrap = FrameLayout(this)
        filterWrap.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        // Edge fades live on the wrapping FrameLayout because HorizontalScrollView can host only one child.
        filterWrap.addView(View(this).apply { setBackgroundResource(R.drawable.bg_fade_left) }, FrameLayout.LayoutParams(dp(28), -1).apply { gravity = Gravity.START })
        filterWrap.addView(View(this).apply { setBackgroundResource(R.drawable.bg_fade_right) }, FrameLayout.LayoutParams(dp(28), -1).apply { gravity = Gravity.END })
        content.addView(filterWrap, LinearLayout.LayoutParams(-1, dp(58)).apply { topMargin = dp(10) })

        // ---- Compact tools row (V12): sort menu + view toggle, chip height, equal weight ----
        val tools = LinearLayout(this)
        val sortLabel = when (sort) {
            "oldest" -> R.string.sort_oldest
            "name" -> R.string.sort_name
            "size" -> R.string.sort_size
            else -> R.string.sort_newest
        }
        val sortButton = button(getString(sortLabel)) {
            val ids = listOf("newest", "oldest", "name", "size")
            val labels = arrayOf(getString(R.string.sort_newest), getString(R.string.sort_oldest), getString(R.string.sort_name), getString(R.string.sort_size))
            MaterialAlertDialogBuilder(this).setTitle(R.string.gallery_sort).setSingleChoiceItems(labels, ids.indexOf(sort)) { dialog, which ->
                sort = ids[which]; remember(); render(); dialog.dismiss()
            }.setNegativeButton(android.R.string.cancel, null).show()
        }
        sortButton.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_engine, 0, 0, 0)
        sortButton.compoundDrawablePadding = dp(8)
        tools.addView(sortButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
        layoutButton = button("") { grid = !grid; remember(); updateLayout(); render() }
        tools.addView(layoutButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        content.addView(tools)

        selectionBar = com.mediahub.grabber.ui.SelectionBar(this,
            { selecting = true; updateSelection() },
            { selection.all(CatalogRules.query(MediaCatalog.items.value, type, search, sort).map { it.id }); updateSelection() },
            { bulkMenu() }, { clearSelection() })
        content.addView(selectionBar)

        val frame = FrameLayout(this)
        list = RecyclerView(this).apply { clipToPadding = false; setPadding(0, dp(8), 0, dp(12)); itemAnimator = null }
        adapter = GalleryAdapter(); list.adapter = adapter
        frame.addView(list, FrameLayout.LayoutParams(-1, -1))

        // Empty state sits directly on the aurora, with a small glass icon tile.
        empty = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(24), dp(20), dp(24), dp(20))
        }
        empty.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_image)
            imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.accent2))
            contentDescription = getString(R.string.gallery_empty)
            setPadding(dp(20), dp(20), dp(20), dp(20))
            setBackgroundResource(R.drawable.bg_glass_card)
        }, LinearLayout.LayoutParams(dp(76), dp(76)))
        empty.addView(text(getString(R.string.gallery_empty_title), 18f).apply {
            gravity = Gravity.CENTER; setTypeface(null, 1); setPadding(0, dp(16), 0, dp(4))
        })
        empty.addView(text(getString(R.string.gallery_empty_sub), 13f, true).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(16)) })
        empty.addView(button(getString(R.string.action_new_download)) {
            navigate(0)
        }.apply { setBackgroundResource(R.drawable.bg_pill_active); setTextColor(getColor(R.color.accent)) })
        frame.addView(empty, FrameLayout.LayoutParams(-1, -1))
        content.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))

        // ---- Floating Liquid Glass bottom navigation capsule (matches MainActivity) ----
        val navigation = FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_glass_nav)
            minimumHeight = resources.getDimensionPixelSize(R.dimen.nav_bar_height)
            elevation = resources.getDimension(R.dimen.elev_nav)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val navIndicator = View(this).apply { setBackgroundResource(R.drawable.bg_nav_tab_active) }
        navigation.addView(navIndicator, FrameLayout.LayoutParams(0, 0).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL })
        val navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            minimumHeight = resources.getDimensionPixelSize(R.dimen.nav_bar_height)
        }
        val navSpec = listOf(
            R.string.nav_grab to R.drawable.ic_nav_grab,
            R.string.nav_browse to R.drawable.ic_nav_browse,
            R.string.nav_gallery to R.drawable.ic_nav_gallery,
            R.string.nav_downloads to R.drawable.ic_nav_downloads
        )
        navTabs.clear()
        navSpec.forEachIndexed { index, (label, icon) ->
            val tab = TextView(this).apply {
                text = getString(label)
                textSize = 10f; maxLines = 1; minHeight = resources.getDimensionPixelSize(R.dimen.nav_bar_height)
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(6))
                setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0)
                compoundDrawablePadding = dp(3)
                background = null
                isSelected = index == 2
                if (index == 2) setTypeface(null, 1)
                setTextColor(getColor(if (index == 2) R.color.text else R.color.muted))
                isFocusable = true; isClickable = true
                setOnClickListener { navigate(TabNavigation.order[index]) }
                LiquidGlass.attachPressSpring(this)
            }
            navTabs += tab
            navRow.addView(tab, LinearLayout.LayoutParams(0, -2, 1f).apply { if (index > 0) marginStart = dp(4) })
        }
        navigation.addView(navRow, FrameLayout.LayoutParams(-1, -2))
        val navMargin = resources.getDimensionPixelSize(R.dimen.page_margin)
        root.addView(navigation, FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.BOTTOM
            setMargins(navMargin, 0, navMargin, dp(16))
        })
        navigation.post {
            val tab = navTabs.getOrNull(2) ?: return@post
            val indicatorHeight = (navigation.height - navigation.paddingTop - navigation.paddingBottom).coerceAtLeast(0)
            navIndicator.layoutParams = FrameLayout.LayoutParams(tab.width, indicatorHeight).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
            navIndicator.translationX = tab.left.toFloat()
        }
        accentListener = AppColors.register { _, _ ->
            val (gStart, gEnd) = AppColors.currentGradient()
            navIndicator.background = LiquidGlass.gradientPill(this, gStart, gEnd, 26f, 0x4DFFFFFF)
            navTabs.forEachIndexed { i, tv ->
                val active = i == 2
                val col = if (active) android.graphics.Color.WHITE else getColor(R.color.muted)
                tv.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(col)
                tv.setTextColor(col)
                tv.setTypeface(null, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            }
        }
        // Keep the content clear of the nav even if the bar grows at fontScale 1.3/2.0:
        // bottom-inset = nav height (bottom - top) + s4 gutter, recomputed on every re-layout.
        navigation.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val padBottom = ((bottom - top) + dp(8)).coerceAtLeast(dp(88))
            if (content.paddingBottom != padBottom) {
                content.setPadding(dp(16), dp(8), dp(16), padBottom)
            }
        }

        updateSelection()
        updateLayout(); LiquidGlass.entranceFadeSlide(top)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                MediaCatalog.items.collect { render() }
            }
        }
        refresh()
    }
    private fun remember() { prefs.edit().putString("type", type).putString("sort", sort).putBoolean("grid", grid).apply() }
    private fun refresh() {
        lifecycleScope.launch {
            runCatching { withContext(Dispatchers.IO) { JobQueue.load(applicationContext); MediaCatalog.backfill(this@GalleryActivity, JobQueue.jobs.value) } }
                .onFailure { Toast.makeText(this@GalleryActivity, R.string.catalog_failed, Toast.LENGTH_LONG).show() }
            images.evictAll(); adapter.notifyDataSetChanged(); render()
        }
    }
    private fun updateLayout() {
        layoutButton.setText(if (grid) R.string.gallery_list else R.string.gallery_grid)
        val columns = if (grid) (resources.configuration.screenWidthDp / 180).coerceIn(2, 4) else 1
        list.layoutManager = GridLayoutManager(this, columns).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (adapter.currentList.getOrNull(position)?.media == null) columns else 1
            }
        }
    }
    private fun render(delayMs: Long = 0) {
        if (!::adapter.isInitialized) return
        renderJob?.cancel()
        renderJob = lifecycleScope.launch {
            delay(delayMs)
            val entries = MediaCatalog.items.value
            val selected = withContext(Dispatchers.Default) { CatalogRules.query(entries, type, search, sort) }
            summary.text = getString(R.string.gallery_summary, selected.size, human(selected.sumOf { it.bytes }))
            summary.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
            val (gStart, gEnd) = AppColors.currentGradient()
            filterButtons.forEach { (key, btn) ->
                val active = key == type
                if (active) {
                    btn.background = LiquidGlass.gradientPill(this@GalleryActivity, gStart, gEnd, 20f, 0x33FFFFFF)
                    btn.setTextColor(android.graphics.Color.WHITE)
                } else {
                    btn.setBackgroundResource(R.drawable.bg_pill)
                    btn.setTextColor(getColor(R.color.muted))
                }
            }
            val rows = mutableListOf<Row>()
            var lastDate = ""
            selected.forEach { item ->
                if (sort in setOf("newest", "oldest")) {
                    val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(item.savedAt))
                    if (date != lastDate) { rows += Row("date:$date", date, null); lastDate = date }
                }
                rows += Row(item.id, "", item)
            }
            selection.retain(selected.map { it.id })
            selectionBar.render(selecting, selection.ids.size); selectionBack.isEnabled = selecting
            // V9: the Select bar only exists when there is something to select.
            selectionBar.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
            adapter.submitList(rows)
            empty.visibility = if (selected.isEmpty()) View.VISIBLE else View.GONE
            list.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        }
    }
    override fun onResume() {
        super.onResume()
        val nowNight = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        if (nowNight != createdNightMode || PalettePrefs.selected(this).key != createdPaletteKey) {
            AppColors.init(applicationContext)
            recreate()
        }
    }
    override fun onDestroy() {
        accentListener?.let { AppColors.unregister(it) }
        super.onDestroy()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        actions.save(outState)
        outState.putBoolean("selecting", selecting)
        outState.putStringArrayList("selection", ArrayList(selection.ids))
        outState.putString("search", search)
    }
    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean =
        tabSwipe?.dispatch(event) { super.dispatchTouchEvent(it) } ?: super.dispatchTouchEvent(event)
    private fun navigate(destination: Int) {
        if (destination == 3) return
        setResult(RESULT_OK, android.content.Intent().putExtra("nav", destination)); finish()
    }
    private fun clearSelection() {
        selecting = false; selection.clear()
        if (::selectionBar.isInitialized) updateSelection()
    }
    private fun updateSelection() {
        selectionBack.isEnabled = selecting
        selectionBar.render(selecting, selection.ids.size)
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
    }
    private fun toggle(item: SavedMedia) { selecting = true; selection.toggle(item.id); updateSelection() }
    private fun bulkMenu() {
        val selected = MediaCatalog.items.value.filter { it.id in selection.ids }
        val labels = arrayOf(getString(R.string.media_share), getString(R.string.favorite_add),
            getString(R.string.favorite_remove), getString(R.string.media_delete))
        MaterialAlertDialogBuilder(this).setTitle(getString(R.string.multi_count, selected.size))
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> actions.share(selected)
                    1, 2 -> lifecycleScope.launch {
                        runCatching { withContext(Dispatchers.IO) {
                            MediaCatalog.items.value.filter { it.id in selected.map { entry -> entry.id }.toSet() && it.favorite != (which == 1) }
                                .forEach { MediaCatalog.favorite(this@GalleryActivity, it.id) }
                        } }.onFailure { Toast.makeText(this@GalleryActivity, R.string.catalog_failed, Toast.LENGTH_LONG).show() }
                        clearSelection()
                    }
                    3 -> actions.confirm(selected)
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }
    private data class Row(val id: String, val label: String, val media: SavedMedia?)
    private inner class GalleryAdapter : ListAdapter<Row, Holder>(object : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(a: Row, b: Row) = a.id == b.id
        override fun areContentsTheSame(a: Row, b: Row) = a == b
    }) {
        override fun getItemViewType(position: Int) = if (getItem(position).media == null) 0 else 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val box = LinearLayout(this@GalleryActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(dp(3), dp(6), dp(3), dp(6)) }
                setPadding(dp(12), dp(12), dp(12), dp(12))
                if (viewType == 1) setBackgroundResource(R.drawable.bg_glass_card)
            }
            if (viewType == 1) LiquidGlass.attachCardRipple(box)
            val title = text("", if (viewType == 0) 13f else 15f, viewType == 0).apply {
                maxLines = 2; setTypeface(null, 1); ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val image = ImageView(this@GalleryActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val detail = text("", 12f, true)
            val more = button(getString(R.string.media_actions)) {}
            if (viewType == 1) box.addView(image, LinearLayout.LayoutParams(-1, dp(if (grid) 104 else 72)).apply { bottomMargin = dp(8) })
            box.addView(title)
            if (viewType == 1) { box.addView(detail); box.addView(more) }
            return Holder(box, title, detail, image, more)
        }
        override fun onBindViewHolder(holder: Holder, position: Int) { holder.bind(getItem(position)) }
        override fun onViewRecycled(holder: Holder) { holder.work?.cancel(); holder.image.setImageDrawable(null) }
    }
    private inner class Holder(val box: LinearLayout, val title: TextView, val detail: TextView, val image: ImageView, val more: TextView) : RecyclerView.ViewHolder(box) {
        var work: kotlinx.coroutines.Job? = null
        fun bind(row: Row) {
            work?.cancel()
            val m = row.media
            title.text = if (m == null) row.label else (if (m.favorite) "★ " else "") + m.title
            if (m == null) return
            if (selecting) title.text = (if (m.id in selection.ids) "☑ " else "☐ ") + title.text
            box.isActivated = m.id in selection.ids
            more.visibility = if (selecting) View.GONE else View.VISIBLE
            detail.text = "${if (m.audio) getString(R.string.gallery_audio) else if (m.image) getString(R.string.photos_tab) else getString(R.string.gallery_video)} · ${human(m.bytes)}"
            // V5: sharp placeholder (gradient + crisp glyph), never a blurred fast-forward glyph.
            image.setImageResource(R.drawable.ic_placeholder_media)
            image.setBackgroundResource(R.drawable.bg_placeholder)
            more.setOnClickListener { actions.menu(m) }
            box.setOnClickListener { if (selecting) toggle(m) else actions.open(m) }; box.setOnLongClickListener { toggle(m); true }
            work = lifecycleScope.launch {
                val accessible = withContext(Dispatchers.IO) {
                    runCatching { contentResolver.query(Uri.parse(m.uri), arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { it.moveToFirst() } == true }.getOrDefault(false)
                }
                if (!accessible) { detail.setText(R.string.media_unavailable); return@launch }
                val bmp = images.get(m.id) ?: imageSlots.withPermit {
                    withContext(Dispatchers.IO) { runCatching { contentResolver.loadThumbnail(Uri.parse(m.uri), Size(240, 160), null) }.getOrNull() }
                }?.also { images.put(m.id, it) }
                ensureActive()
                if (bmp != null) image.setImageBitmap(bmp)
            }
        }
    }
}
