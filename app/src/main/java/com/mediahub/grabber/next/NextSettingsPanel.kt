package com.mediahub.grabber.next

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import com.mediahub.grabber.AppColors
import com.mediahub.grabber.AppTheme
import com.mediahub.grabber.BuildInfo
import com.mediahub.grabber.ClipWatch
import com.mediahub.grabber.CommunityLinks
import com.mediahub.grabber.Diag
import com.mediahub.grabber.ExtractionSnapshots
import com.mediahub.grabber.InfoCache
import com.mediahub.grabber.engine.LogReporter
import com.mediahub.grabber.PalettePrefs
import com.mediahub.grabber.Palettes
import com.mediahub.grabber.Prefs
import com.mediahub.grabber.R
import com.mediahub.grabber.SpeedTest
import com.mediahub.grabber.Support
import com.mediahub.grabber.SupportDetails
import com.mediahub.grabber.SupportPrefs
import com.mediahub.grabber.ThemeChoice
import com.mediahub.grabber.engine.AppUpdater
import com.mediahub.grabber.engine.DirectStreamCache
import com.mediahub.grabber.ui.LogReportConsentDialog
import com.mediahub.grabber.ui.LogViewerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * In-tab Next Settings sections (Appearance, Downloads, Media, Advanced, About).
 * Every control calls the real Prefs/engine APIs directly — SettingsActivity is never opened.
 */
class NextSettingsPanel(
    private val activity: NextDesignActivity,
    private val onPickFolder: () -> Unit
) {
    private var currentSection: String = "appearance"
    private var container: LinearLayout? = null
    @Volatile private var speedTesting = false

    fun render(section: String, target: LinearLayout) {
        currentSection = section
        container = target
        refresh()
    }

    fun refresh() {
        val target = container ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        target.removeAllViews()
        when (currentSection) {
            "appearance" -> renderAppearance(target)
            "downloads" -> renderDownloads(target)
            "media" -> renderMedia(target)
            "advanced" -> renderAdvanced(target)
            else -> renderAbout(target)
        }
    }

    private val ctx: Context get() = activity

    // ------------------------------------------------------------------ builders

    private fun groupLabel(parent: LinearLayout, text: String) {
        parent.addView(TextView(ctx).apply {
            this.text = text
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(NextUi.accentText(ctx))
            setPadding(NextUi.pxInt(ctx, 4f), NextUi.pxInt(ctx, 16f), 0, NextUi.pxInt(ctx, 8f))
        })
    }

    private fun toggleRow(
        parent: LinearLayout,
        title: String,
        sub: String,
        checked: Boolean,
        onFlip: (Boolean) -> Unit
    ) {
        val accent = AppColors.currentAccent()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = NextUi.pxInt(ctx, 68f)
            setPadding(NextUi.pxInt(ctx, 14f), NextUi.pxInt(ctx, 12f), NextUi.pxInt(ctx, 14f), NextUi.pxInt(ctx, 12f))
            background = NextUi.ripple(ctx, NextUi.rect(ctx, NextUi.surface(ctx), 20f, NextUi.stroke(ctx), 1f), 20f, accent)
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = NextUi.pxInt(ctx, 12f)
            }
        }
        texts.addView(TextView(ctx).apply {
            text = title
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (checked) NextUi.text(ctx) else NextUi.text(ctx))
        })
        if (sub.isNotBlank()) {
            texts.addView(TextView(ctx).apply {
                text = sub
                textSize = 12f
                setTextColor(NextUi.muted(ctx))
                setPadding(0, NextUi.pxInt(ctx, 3f), 0, 0)
            })
        }
        card.addView(texts)

        val sw = SwitchMaterial(ctx).apply {
            isChecked = checked
            isClickable = false
            isFocusable = false
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.WHITE, NextUi.muted(ctx))
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(accent, NextUi.stroke(ctx))
            )
        }
        card.addView(sw)
        card.setOnClickListener { onFlip(!checked) }
        parent.addView(card, cardLp())
    }

    private fun valueRow(
        parent: LinearLayout,
        title: String,
        sub: String?,
        value: String? = null,
        onClick: (() -> Unit)? = null
    ) {
        val accent = AppColors.currentAccent()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = NextUi.pxInt(ctx, 62f)
            setPadding(NextUi.pxInt(ctx, 14f), NextUi.pxInt(ctx, 12f), NextUi.pxInt(ctx, 14f), NextUi.pxInt(ctx, 12f))
            background = if (onClick != null) {
                NextUi.ripple(ctx, NextUi.rect(ctx, NextUi.surface(ctx), 20f, NextUi.stroke(ctx), 1f), 20f, accent)
            } else {
                NextUi.rect(ctx, NextUi.surface(ctx), 20f, NextUi.stroke(ctx), 1f)
            }
        }
        card.addView(TextView(ctx).apply {
            text = title
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(NextUi.text(ctx))
        })
        if (!value.isNullOrBlank()) {
            card.addView(TextView(ctx).apply {
                text = value
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(NextUi.accentText(ctx))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, NextUi.pxInt(ctx, 4f), 0, 0)
            })
        }
        if (!sub.isNullOrBlank()) {
            card.addView(TextView(ctx).apply {
                text = sub
                textSize = 12f
                setTextColor(NextUi.muted(ctx))
                setPadding(0, NextUi.pxInt(ctx, 5f), 0, 0)
            })
        }
        if (onClick != null) {
            card.isClickable = true
            card.isFocusable = true
            card.setOnClickListener { onClick() }
        }
        parent.addView(card, cardLp())
    }

    private fun chipGroup(
        parent: LinearLayout,
        labels: List<String>,
        selectedIndex: Int,
        onPick: (Int) -> Unit
    ) {
        val accent = AppColors.currentAccent()
        val holder = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(NextUi.pxInt(ctx, 12f), NextUi.pxInt(ctx, 12f), NextUi.pxInt(ctx, 12f), NextUi.pxInt(ctx, 12f))
            background = NextUi.rect(ctx, NextUi.surface(ctx), 20f, NextUi.stroke(ctx), 1f)
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labels.forEachIndexed { i, label ->
            val on = i == selectedIndex
            val chip = TextView(ctx).apply {
                text = label
                textSize = 13f
                setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (on) NextUi.ctaText(ctx) else NextUi.text(ctx))
                gravity = Gravity.CENTER
                minimumHeight = NextUi.pxInt(ctx, 40f)
                setPadding(NextUi.pxInt(ctx, 16f), NextUi.pxInt(ctx, 9f), NextUi.pxInt(ctx, 16f), NextUi.pxInt(ctx, 9f))
                background = if (on) {
                    NextUi.grad(ctx, NextUi.ctaColors(ctx), 19f)
                } else {
                    NextUi.rect(ctx, NextUi.input(ctx), 19f, NextUi.stroke(ctx), 1f)
                }
                setOnClickListener { onPick(i) }
            }
            row.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (i > 0) marginStart = NextUi.pxInt(ctx, 8f)
            })
        }
        holder.addView(HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(row)
        })
        parent.addView(holder, cardLp())
    }

    private fun actionPairRow(
        parent: LinearLayout,
        leftLabel: String,
        onLeft: () -> Unit,
        rightLabel: String?,
        onRight: (() -> Unit)?
    ) {
        val accent = AppColors.currentAccent()
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(TextView(ctx).apply {
            text = leftLabel
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = NextUi.ripple(ctx, NextUi.grad(ctx, NextUi.ctaColors(ctx), 18f), 18f, accent)
            setOnClickListener { onLeft() }
        }, LinearLayout.LayoutParams(0, NextUi.pxInt(ctx, 46f), 1f).apply {
            marginEnd = if (rightLabel != null) NextUi.pxInt(ctx, 10f) else 0
        })
        if (rightLabel != null && onRight != null) {
            row.addView(TextView(ctx).apply {
                text = rightLabel
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTextColor(NextUi.text(ctx))
                background = NextUi.ripple(ctx, NextUi.rect(ctx, NextUi.raised(ctx), 18f, NextUi.stroke(ctx), 1f), 18f, accent)
                setOnClickListener { onRight() }
            }, LinearLayout.LayoutParams(0, NextUi.pxInt(ctx, 46f), 1f))
        }
        parent.addView(row, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = NextUi.pxInt(ctx, 12f) })
    }

    private fun cardLp() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = NextUi.pxInt(ctx, 10f) }

    private fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ sections

    private fun renderAppearance(root: LinearLayout) {
        groupLabel(root, ctx.getString(R.string.theme_title))
        val labels = listOf(
            ctx.getString(R.string.theme_system),
            ctx.getString(R.string.theme_light),
            ctx.getString(R.string.theme_dark)
        )
        val cur = ThemeChoice.values.indexOf(AppTheme.selected(ctx)).coerceAtLeast(0)
        chipGroup(root, labels, cur) { idx ->
            val choice = ThemeChoice.values[idx]
            if (AppTheme.selected(ctx) != choice) {
                AppTheme.choose(ctx, choice)
                activity.recreate()
            }
        }

        groupLabel(root, ctx.getString(R.string.palette_title))
        val currentKey = PalettePrefs.selected(ctx).key
        valueRow(
            root,
            ctx.getString(R.string.palette_title),
            ctx.getString(R.string.palette_subtitle),
            PalettePrefs.selected(ctx).name
        )
        buildSwatches(root, currentKey)

        groupLabel(root, ctx.getString(R.string.motion_title))
        val sp = ctx.getSharedPreferences("motion", Context.MODE_PRIVATE)
        val reduce = sp.getBoolean("reduce", false)
        toggleRow(
            root,
            ctx.getString(R.string.next_motion_reduce),
            ctx.getString(R.string.next_motion_reduce_sub),
            reduce
        ) { on ->
            sp.edit().putBoolean("reduce", on).apply()
            refresh()
        }
    }

    private fun buildSwatches(root: LinearLayout, selectedKey: String) {
        val holder = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(NextUi.pxInt(ctx, 12f), NextUi.pxInt(ctx, 12f), NextUi.pxInt(ctx, 12f), NextUi.pxInt(ctx, 8f))
            background = NextUi.rect(ctx, NextUi.surface(ctx), 20f, NextUi.stroke(ctx), 1f)
            // Never let child swatches steal touch focus from a single tap inside a ScrollView.
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        val circleViews = mutableMapOf<String, TextView>()
        val labelViews = mutableMapOf<String, TextView>()

        fun applyHighlight(keyNow: String) {
            val hi = AppColors.currentAccent()
            circleViews.forEach { (k, v) ->
                val on = k == keyNow
                v.text = if (on) "✓" else ""
                val pal = Palettes.byKey(k)
                v.background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(pal.gradientStart, pal.gradientEnd)
                ).apply {
                    shape = GradientDrawable.OVAL
                    setStroke(
                        NextUi.pxInt(ctx, if (on) 2.5f else 1f).coerceAtLeast(1),
                        if (on) hi else Color.TRANSPARENT
                    )
                }
            }
            labelViews.forEach { (k, tvw) ->
                tvw.setTextColor(if (k == keyNow) NextUi.accentText(ctx) else NextUi.muted(ctx))
            }
        }

        Palettes.ALL.chunked(3).forEach { rowPalettes ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            rowPalettes.forEach { p ->
                val cell = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    isFocusable = false
                    isFocusableInTouchMode = false
                    isClickable = true
                    setPadding(NextUi.pxInt(ctx, 4f), NextUi.pxInt(ctx, 6f), NextUi.pxInt(ctx, 4f), NextUi.pxInt(ctx, 8f))
                }
                val circle = TextView(ctx).apply {
                    textSize = 17f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    isFocusable = false
                }
                val side = NextUi.pxInt(ctx, 44f)
                cell.addView(circle, LinearLayout.LayoutParams(side, side))
                val label = TextView(ctx).apply {
                    text = p.name
                    textSize = 10.5f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    setPadding(0, NextUi.pxInt(ctx, 5f), 0, 0)
                    isFocusable = false
                }
                labelViews[p.key] = label
                circleViews[p.key] = circle
                cell.addView(label, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                cell.setOnClickListener {
                    // Apply instantly (no 420ms delayed lag) and refresh chrome on a single tap.
                    PalettePrefs.setSelected(ctx, p.key)
                    AppColors.applyPalette(PalettePrefs.selected(ctx), ctx, animate = false)
                    activity.onPaletteSelectedInNextSettings()
                    applyHighlight(p.key)
                }
                row.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            repeat(3 - rowPalettes.size) {
                row.addView(Space(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            }
            holder.addView(row)
        }
        applyHighlight(selectedKey)
        root.addView(holder, cardLp())
    }

    private fun renderDownloads(root: LinearLayout) {
        groupLabel(root, ctx.getString(R.string.settings_downloads))
        valueRow(
            root,
            ctx.getString(R.string.next_set_folder_title),
            ctx.getString(R.string.next_set_folder_sub),
            Prefs.destinationLabel(ctx)
        )
        actionPairRow(
            root,
            ctx.getString(R.string.next_set_folder_choose),
            onLeft = { onPickFolder() },
            rightLabel = ctx.getString(R.string.next_set_folder_reset),
            onRight = {
                Prefs.setTree(ctx, null, "")
                toast(ctx.getString(R.string.next_set_folder_reset))
                refresh()
            }
        )

        valueRow(
            root,
            ctx.getString(R.string.next_set_parallel_title),
            ctx.getString(R.string.next_set_parallel_sub, Prefs.parallelDownloads(ctx)),
            Prefs.parallelDownloads(ctx).toString()
        )
        chipGroup(root, (1..10).map { it.toString() }, Prefs.parallelDownloads(ctx) - 1) { idx ->
            Prefs.setParallelDownloads(ctx, idx + 1)
            refresh()
        }

        val parallel = Prefs.parallelDownloads(ctx)
        val connections = if (parallel == 1) 16 else (40 / parallel).coerceIn(4, 16)
        valueRow(
            root,
            ctx.getString(R.string.transfer_title),
            ctx.getString(R.string.transfer_subtitle),
            null
        ) {
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.transfer_title)
                .setMessage(ctx.getString(R.string.transfer_details, connections, parallel))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }

        toggleRow(
            root,
            ctx.getString(R.string.set_history_title),
            ctx.getString(R.string.set_history_sub),
            Prefs.keepHistory(ctx)
        ) { on ->
            activity.lifecycleScope.launch {
                withContext(Dispatchers.IO) { Prefs.setKeepHistory(ctx, on) }
                activity.onHistoryPrefToggled()
                refresh()
            }
        }

        valueRow(
            root,
            ctx.getString(R.string.history_clear_title),
            ctx.getString(R.string.history_clear_sub),
            null
        ) { confirmClearHistory() }

        toggleRow(
            root,
            ctx.getString(R.string.set_wifi_title),
            ctx.getString(R.string.set_wifi_sub),
            Prefs.wifiOnly(ctx)
        ) { on ->
            Prefs.setWifiOnly(ctx, on)
            refresh()
        }
    }

    private fun renderMedia(root: LinearLayout) {
        groupLabel(root, ctx.getString(R.string.next_settings_media))
        toggleRow(
            root,
            ctx.getString(R.string.next_browser_grab_title),
            ctx.getString(R.string.next_browser_grab_sub),
            Prefs.browserGrabButton(ctx)
        ) { on ->
            Prefs.setBrowserGrabButton(ctx, on)
            activity.updateBrowserGrabSetting()
            refresh()
        }
        toggleRow(root, ctx.getString(R.string.set_mp3_title), ctx.getString(R.string.set_mp3_sub), Prefs.mp3Default(ctx)) { on ->
            Prefs.setMp3Default(ctx, on); refresh()
        }
        toggleRow(root, ctx.getString(R.string.set_subs_title), ctx.getString(R.string.set_subs_sub), Prefs.embedSubs(ctx)) { on ->
            Prefs.setEmbedSubs(ctx, on); refresh()
        }
        toggleRow(root, ctx.getString(R.string.set_thumb_title), ctx.getString(R.string.set_thumb_sub), Prefs.embedThumbnail(ctx)) { on ->
            Prefs.setEmbedThumbnail(ctx, on); refresh()
        }
        toggleRow(root, ctx.getString(R.string.set_sponsor_title), ctx.getString(R.string.set_sponsor_sub), Prefs.sponsorBlock(ctx)) { on ->
            Prefs.setSponsorBlock(ctx, on); refresh()
        }

        groupLabel(root, ctx.getString(R.string.nav_grab))
        toggleRow(root, ctx.getString(R.string.set_ask_title), ctx.getString(R.string.set_ask_sub), Prefs.askOnLink(ctx)) { on ->
            Prefs.setAskOnLink(ctx, on); refresh()
        }
        toggleRow(root, ctx.getString(R.string.set_clip_title), ctx.getString(R.string.set_clip_sub), Prefs.watchClipboard(ctx)) { on ->
            Prefs.setWatchClipboard(ctx, on)
            ClipWatch.stop(ctx.applicationContext)
            ClipWatch.dismiss(ctx)
            activity.updateClipboardWatchSetting()
            refresh()
        }
    }

    private fun renderAdvanced(root: LinearLayout) {
        groupLabel(root, ctx.getString(R.string.settings_engine))
        val modeLabels = listOf(
            ctx.getString(R.string.engine_aria2),
            ctx.getString(R.string.engine_builtin),
            ctx.getString(R.string.engine_auto)
        )
        val modes = listOf("aria2", "native", "auto")
        val curIdx = modes.indexOf(Prefs.engineMode(ctx)).coerceAtLeast(0)
        valueRow(root, ctx.getString(R.string.pref_engine_mode), null, modeLabels[curIdx]) {
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.pref_engine_mode)
                .setSingleChoiceItems(modeLabels.toTypedArray(), curIdx) { dialog, idx ->
                    Prefs.setEngineMode(ctx, modes[idx])
                    dialog.dismiss()
                    refresh()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        valueRow(
            root,
            ctx.getString(R.string.next_set_speed_test_title),
            speedResultText(),
            null
        ) { runSpeedTest() }

        valueRow(root, ctx.getString(R.string.next_set_cache_title), ctx.getString(R.string.next_set_cache_sub)) {
            InfoCache.clear(ctx)
            ExtractionSnapshots.store.clear()
            DirectStreamCache.clear()
            toast(ctx.getString(R.string.next_set_cache_done))
        }

        valueRow(
            root,
            ctx.getString(R.string.next_set_engine_details),
            ctx.getString(R.string.next_set_engine_details_sub)
        ) { showEngineDetails() }

    }

    private fun speedResultText(): String {
        if (speedTesting) return ctx.getString(R.string.next_speed_testing)
        val engine = SpeedTest.chosen(ctx)
        val bps = SpeedTest.lastBps(ctx)
        return if (engine == null) ctx.getString(R.string.next_set_speed_test_sub)
        else "${if (engine == SpeedTest.Engine.ARIA2) "aria2c" else "Built-in"} · ${NextUi.formatBps(bps.toDouble())}"
    }

    private fun runSpeedTest() {
        if (speedTesting) return
        speedTesting = true
        refresh()
        activity.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { SpeedTest.run(ctx.applicationContext) } }
            speedTesting = false
            res.onSuccess { r ->
                toast(r.note)
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                toast(ctx.getString(R.string.status_error))
            }
            refresh()
        }
    }

    private fun confirmClearHistory() {
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.history_clear_title)
            .setMessage(R.string.history_clear_confirm)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.history_clear_title) { _, _ ->
                activity.clearDownloadHistoryAndRefresh()
            }
            .show()
    }

    private fun showEngineDetails() {
        runCatching { ctx.startActivity(Intent(ctx, LogViewerActivity::class.java)) }
    }

    private fun openSupportUrl(url: String) {
        if (!SupportDetails.isOpenableHttpsUrl(url)) return
        val ok = runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.isSuccess
        if (!ok) copyText("Link", url)
    }

    private fun supportMethodCard(
        parent: LinearLayout,
        title: String,
        value: String,
        hint: String,
        copyLabel: String,
        copyValue: String,
        openUrl: String?
    ) {
        val accent = AppColors.currentAccent()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(NextUi.pxInt(ctx, 14f), NextUi.pxInt(ctx, 12f), NextUi.pxInt(ctx, 14f), NextUi.pxInt(ctx, 12f))
            background = NextUi.rect(ctx, NextUi.surface(ctx), 20f, NextUi.stroke(ctx), 1f)
        }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(ctx).apply {
            text = title
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(NextUi.text(ctx))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        header.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.next_action_copy)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(NextUi.accentText(ctx))
            gravity = Gravity.CENTER
            setPadding(NextUi.pxInt(ctx, 12f), NextUi.pxInt(ctx, 6f), NextUi.pxInt(ctx, 12f), NextUi.pxInt(ctx, 6f))
            background = NextUi.ripple(ctx, NextUi.rect(ctx, NextUi.raised(ctx), 14f), 14f, accent)
            setOnClickListener {
                if (copyValue.isNotBlank()) {
                    copyText(copyLabel, copyValue)
                    toast(ctx.getString(R.string.support_copied))
                }
            }
        })

        if (openUrl != null && SupportDetails.isOpenableHttpsUrl(openUrl)) {
            val openBtn = TextView(ctx).apply {
                text = ctx.getString(R.string.support_open_label)
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(NextUi.pxInt(ctx, 12f), NextUi.pxInt(ctx, 6f), NextUi.pxInt(ctx, 12f), NextUi.pxInt(ctx, 6f))
                background = NextUi.ripple(ctx, NextUi.rect(ctx, accent, 14f), 14f, accent)
                setOnClickListener { openSupportUrl(openUrl) }
            }
            header.addView(openBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = NextUi.pxInt(ctx, 8f) })
        }
        card.addView(header)

        card.addView(TextView(ctx).apply {
            text = value
            textSize = 13f
            setTextIsSelectable(true)
            setTextColor(NextUi.text(ctx))
            setPadding(0, NextUi.pxInt(ctx, 6f), 0, 0)
        })
        if (hint.isNotBlank()) {
            card.addView(TextView(ctx).apply {
                text = hint
                textSize = 11f
                setTextColor(NextUi.muted(ctx))
                setPadding(0, NextUi.pxInt(ctx, 4f), 0, 0)
            })
        }
        parent.addView(card, cardLp())
    }

    private fun renderAbout(root: LinearLayout) {
        groupLabel(root, ctx.getString(R.string.next_settings_about))
        valueRow(
            root,
            ctx.getString(R.string.app_name),
            ctx.getString(R.string.next_about_version_label, BuildInfo.version),
            null
        ) { checkUpdates() }

        valueRow(
            root,
            ctx.getString(R.string.pref_push_logs),
            ctx.getString(R.string.pref_push_logs_sub)
        ) { LogReportConsentDialog.show(activity) }

        valueRow(
            root,
            ctx.getString(R.string.pref_telegram),
            ctx.getString(R.string.pref_telegram_sub)
        ) { runCatching { CommunityLinks.openTelegram(ctx) } }

        groupLabel(root, ctx.getString(R.string.donate_title))
        // Stable 6.0.0 shows only the built-in BaridiMob/CCP methods; on-phone support
        // editing is removed until a later update, so saved local overrides are ignored here.
        val d = SupportPrefs.defaults(ctx)
        supportMethodCard(
            parent = root,
            title = "BaridiMob (RIP)",
            value = d.formattedRip,
            hint = ctx.getString(R.string.support_baridimob_hint),
            copyLabel = "RIP",
            copyValue = d.copyableRip,
            openUrl = null
        )

        supportMethodCard(
            parent = root,
            title = "CCP" + if (d.ccpKey.isNotBlank()) " (clé ${d.ccpKey})" else "",
            value = d.ccpDisplay,
            hint = ctx.getString(R.string.support_ccp_hint),
            copyLabel = "CCP + clé",
            copyValue = d.ccpDisplay,
            openUrl = null
        )


        if (BuildInfo.isDebug) {
            valueRow(
                root,
                "Build",
                BuildInfo.display()
            )
        }
    }

    private fun checkUpdates() {
        toast(ctx.getString(R.string.checking_updates))
        activity.lifecycleScope.launch {
            val rel = withContext(Dispatchers.IO) {
                runCatching { AppUpdater.checkForUpdate(activity, force = true) }.getOrNull()
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (rel != null) {
                runCatching { AppUpdater.showUpdateDialog(activity, rel) }
            } else {
                toast(ctx.getString(R.string.up_to_date, BuildInfo.version))
            }
        }
    }

    private fun copyText(label: String, text: String) {
        runCatching {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            toast(ctx.getString(R.string.next_copied_toast))
        }
    }
}
