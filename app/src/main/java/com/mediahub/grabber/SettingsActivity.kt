package com.mediahub.grabber

import android.animation.ObjectAnimator
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.doAfterTextChanged
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import com.mediahub.grabber.databinding.ActivitySettingsBinding
import com.mediahub.grabber.engine.AppUpdater
import com.mediahub.grabber.engine.LogReporter
import com.mediahub.grabber.ui.LiquidGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {

    private lateinit var b: ActivitySettingsBinding
    @Volatile private var testingSpeed = false
    private var runningDiagnostics = false

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        val name = DocumentFile.fromTreeUri(this, uri)?.name ?: "Chosen folder"
        Prefs.setTree(this, uri.toString(), name)
        render()
        toast("Downloads will be saved to $name")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)

        LiquidGlass.enableEdgeToEdge(this, b.root)
        LiquidGlass.applyBackdropBlur(b.auroraBackdrop, 30f)
        LiquidGlass.attachPressSpring(
            b.back, b.rowTheme, b.rowPalette, b.rowMotion, b.rowFolder, b.rowFolderReset,
            b.rowAsk.root, b.rowClip.root, b.rowHistory.root, b.rowParallel, b.rowMp3.root, b.rowWifiOnly.root, b.rowEmbedSubs.root,
            b.rowEmbedThumb.root, b.rowSponsorBlock.root, b.rowCache, b.rowEngine, b.rowEngineMode, b.rowSpeedTest,
            b.rowTransferInfo, b.rowPushLogs, b.rowTelegram, b.rowCheckUpdates, b.btnDonate,
            b.btnCopyRip, b.btnCopyCcp
        )
        // Radius-masked ripple on every tappable settings card (clipped to r_card), composing
        // with the press-spring. No RenderEffect on these — the blur contract keeps blur on the
        // decorative aurora backdrop only.
        LiquidGlass.attachCardRipple(b.rowTheme)
        LiquidGlass.attachCardRipple(b.rowPalette)
        LiquidGlass.attachCardRipple(b.rowMotion)
        LiquidGlass.attachCardRipple(b.rowFolder)
        LiquidGlass.attachCardRipple(b.rowParallel)
        LiquidGlass.attachCardRipple(b.rowDonate)
        LiquidGlass.attachCardRipple(b.rowTelegram)
        LiquidGlass.attachCardRipple(b.rowEngineMode)
        LiquidGlass.attachCardRipple(b.rowSpeedTest)
        LiquidGlass.attachCardRipple(b.rowAsk.root)
        LiquidGlass.attachCardRipple(b.rowClip.root)
        LiquidGlass.attachCardRipple(b.rowHistory.root)
        LiquidGlass.attachCardRipple(b.rowMp3.root)
        LiquidGlass.attachCardRipple(b.rowWifiOnly.root)
        LiquidGlass.attachCardRipple(b.rowEmbedSubs.root)
        LiquidGlass.attachCardRipple(b.rowEmbedThumb.root)
        LiquidGlass.attachCardRipple(b.rowSponsorBlock.root)
        // The search field stays sharp: RenderEffect blurs the whole subtree
        // (hint + typed query). Glass depth comes from the aurora backdrop.
        LiquidGlass.entranceFadeSlide(b.settingsSearch, 60L)
        b.settingsSearch.setOnFocusChangeListener { _, hasFocus ->
            val anim = ObjectAnimator.ofFloat(b.searchGradientRing, "alpha", if (hasFocus) 1f else 0f)
            anim.duration = 280
            anim.start()
            val spin = ObjectAnimator.ofFloat(b.searchGradientRing, "rotation", 0f, 360f)
            spin.duration = 900
            if (hasFocus) spin.start()
        }

        var motionSyncing = false
        b.switchMotion.setOnCheckedChangeListener { _, isChecked ->
            if (motionSyncing) return@setOnCheckedChangeListener
            motionSyncing = true
            getSharedPreferences("motion", MODE_PRIVATE).edit().putBoolean("reduce", isChecked).apply()
            render()
            motionSyncing = false
        }
        b.rowMotion.setOnClickListener {
            val sp = getSharedPreferences("motion", MODE_PRIVATE)
            sp.edit().putBoolean("reduce", !sp.getBoolean("reduce", false)).apply()
            render()
        }
        b.rowTheme.setOnClickListener { showThemePicker() }
        b.themeSystem.setOnClickListener { selectTheme(ThemeChoice.SYSTEM) }
        b.themeLight.setOnClickListener { selectTheme(ThemeChoice.LIGHT) }
        b.themeDark.setOnClickListener { selectTheme(ThemeChoice.DARK) }
        b.settingsSearchToggle.setOnClickListener {
            val open = b.settingsDiscovery.visibility != View.VISIBLE
            b.settingsDiscovery.visibility = if (open) View.VISIBLE else View.GONE
            if (open) b.settingsSearch.requestFocus()
        }
        b.rowLanguage.setOnClickListener {
            val intent = if (android.os.Build.VERSION.SDK_INT >= 33)
                Intent(android.provider.Settings.ACTION_APP_LOCALE_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
            else Intent(android.provider.Settings.ACTION_LOCALE_SETTINGS)
            runCatching { startActivity(intent) }.onFailure { toast(getString(R.string.language_system)) }
        }
        b.back.setOnClickListener { finish() }
        b.rowTransferInfo.setOnClickListener {
            val parallel = Prefs.parallelDownloads(this)
            val connections = if (parallel == 1) 16 else (40 / parallel).coerceIn(4, 16)
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.transfer_title)
                .setMessage(getString(R.string.transfer_details, connections, parallel))
                .setPositiveButton(android.R.string.ok, null).show()
        }
        b.rowFolder.setOnClickListener { pickFolder.launch(null) }
        b.rowFolderReset.setOnClickListener {
            Prefs.setTree(this, null, "")
            render()
            toast("Back to Gallery")
        }
        b.rowAsk.root.setOnClickListener { Prefs.setAskOnLink(this, !Prefs.askOnLink(this)); render() }
        b.rowClip.root.setOnClickListener {
            Prefs.setWatchClipboard(this, !Prefs.watchClipboard(this)).also {
                if (!Prefs.watchClipboard(this)) {
                    ClipWatch.stop(this)
                    ClipWatch.dismiss(this)
                }
            }
            render()
        }
        b.rowHistory.root.setOnClickListener { Prefs.setKeepHistory(this, !Prefs.keepHistory(this)); render() }
        b.rowMp3.root.setOnClickListener { Prefs.setMp3Default(this, !Prefs.mp3Default(this)); render() }
        b.rowWifiOnly.root.setOnClickListener { Prefs.setWifiOnly(this, !Prefs.wifiOnly(this)); render() }
        b.rowEmbedSubs.root.setOnClickListener { Prefs.setEmbedSubs(this, !Prefs.embedSubs(this)); render() }
        b.rowEmbedThumb.root.setOnClickListener { Prefs.setEmbedThumbnail(this, !Prefs.embedThumbnail(this)); render() }
        b.rowSponsorBlock.root.setOnClickListener { Prefs.setSponsorBlock(this, !Prefs.sponsorBlock(this)); render() }

        b.rowCache.setOnClickListener {
            InfoCache.clear(this)
            ExtractionSnapshots.store.clear()
            com.mediahub.grabber.engine.DirectStreamCache.clear()
            toast("Cached link data cleared")
            render()
        }
        b.rowEngine.setOnClickListener { showEngineInfo() }
        b.rowPushLogs.visibility = if (LogReporter.isConfigured) View.VISIBLE else View.GONE
        b.rowPushLogs.setOnClickListener { confirmPushLogs() }
        b.rowTelegram.setOnClickListener { showTelegramPopup() }
        b.rowCheckUpdates.setOnClickListener { checkUpdates() }
        b.version.setOnClickListener { checkUpdates() }

        b.btnDonate.setOnClickListener { showDonationPopup() }
        b.btnCopyRip.setOnClickListener { copy("RIP", Support.RIP) }
        b.btnCopyCcp.setOnClickListener { copy("CCP + clé", Support.ccpPretty) }
        b.btnCopyRedot.setOnClickListener { copy("RedotPay UID", Support.REDOTPAY_ID) }
        buildParallelChips()
        b.rowEngineMode.setOnClickListener { showEngineModePicker() }
        b.rowSpeedTest.setOnClickListener { runSpeedTest() }
        b.rowPalette.setOnClickListener { scrollTo(b.paletteSwatches) }
        renderEngineMode()
        renderSpeedTest()
        renderDonation()
        buildPaletteSwatches()
        render()
        setupDiscovery()
    }

    private fun scrollTo(view: View) {
        b.settingsScroll.post { b.settingsScroll.smoothScrollTo(0, view.top); view.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED) }
    }

    private fun setupDiscovery() {
        val content = b.settingsScroll.getChildAt(0) as LinearLayout
        val children = (0 until content.childCount).map { content.getChildAt(it) }
        val baseVisibility = children.associateWith { it.visibility }
        fun words(view: View): String = when (view) {
            is TextView -> view.text.toString()
            is android.view.ViewGroup -> (0 until view.childCount).joinToString(" ") { words(view.getChildAt(it)) }
            else -> ""
        }
        val index = children.associateWith { words(it).lowercase(java.util.Locale.ROOT) }
        fun filter(value: String) {
            val tokens = value.trim().lowercase(java.util.Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
            var matches = 0
            children.forEach { view ->
                val visible = baseVisibility[view] == View.VISIBLE && (tokens.isEmpty() ||
                    view is android.view.ViewGroup && tokens.all { index[view].orEmpty().contains(it) })
                view.visibility = if (visible) View.VISIBLE else View.GONE
                if (visible && view is android.view.ViewGroup) matches++
            }
            b.settingsNoResults.visibility = if (matches == 0) View.VISIBLE else View.GONE
        }
        b.settingsSearch.doAfterTextChanged { filter(it?.toString().orEmpty()) }
        listOf(R.string.settings_appearance to b.rowTheme, R.string.settings_downloads to b.rowFolder,
            R.string.settings_engine to b.rowEngineMode, R.string.settings_help to b.rowCheckUpdates).forEach { (label, target) ->
            val chip = TextView(this).apply {
                setText(label); textSize = 13f; setTextColor(getColor(R.color.accent)); gravity = android.view.Gravity.CENTER
                setPadding(16, 8, 16, 8); minHeight = (48 * resources.displayMetrics.density).toInt()
                setBackgroundResource(R.drawable.bg_pill); isFocusable = true
                setOnClickListener {
                    b.settingsSearch.setText("")
                    (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(b.settingsSearch.windowToken, 0)
                    b.settingsSearch.clearFocus()
                    scrollTo(target)
                }
            }
            b.settingsCategories.addView(chip)
        }
    }

    private fun confirmPushLogs() {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pref_push_logs)
            .setMessage(R.string.push_logs_confirm)
            .setPositiveButton(R.string.action_send) { _, _ ->
                toast(getString(R.string.push_logs_sending))
                lifecycleScope.launch {
                    LogReporter.pushLog(applicationContext)
                        .onSuccess { toast(getString(R.string.push_logs_ok)) }
                        .onFailure { toast(getString(R.string.push_logs_fail)) }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun checkUpdates() {
        toast(getString(R.string.checking_updates))
        lifecycleScope.launch {
            val rel = AppUpdater.checkForUpdate(this@SettingsActivity, force = true)
            if (rel != null) AppUpdater.showUpdateDialog(this@SettingsActivity, rel)
            else toast(getString(R.string.up_to_date, BuildInfo.version))
        }
    }

    private fun themeLabels() = arrayOf(getString(R.string.theme_system), getString(R.string.theme_light), getString(R.string.theme_dark))

    private fun showThemePicker() {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.theme_title)
            .setSingleChoiceItems(themeLabels(), ThemeChoice.values.indexOf(AppTheme.selected(this))) { dialog, index ->
                dialog.dismiss()
                selectTheme(ThemeChoice.values[index])
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun selectTheme(choice: String) {
        AppTheme.choose(this, choice)
        recreate()
    }

    private fun renderThemeSegments() {
        val active = AppTheme.selected(this)
        val palette = PalettePrefs.selected(this)
        val segmentColor = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(palette.gradientStart, palette.gradientEnd)
        ).apply { cornerRadius = 24f * resources.displayMetrics.density }
        listOf(
            b.themeSystem to ThemeChoice.SYSTEM,
            b.themeLight to ThemeChoice.LIGHT,
            b.themeDark to ThemeChoice.DARK
        ).forEach { (view, choice) ->
            val selected = choice == active
            view.background = if (selected) segmentColor else null
            view.setTextColor(getColor(if (selected) R.color.cta_text else R.color.muted))
            view.isSelected = selected
        }
    }

    // ---- Palette picker ----

    private fun buildPaletteSwatches() {
        b.paletteSwatches.removeAllViews()
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val selectedKey = PalettePrefs.selected(this).key
        Palettes.ALL.chunked(3).forEach { palettes ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            palettes.forEach { palette ->
                val selected = palette.key == selectedKey
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = android.view.Gravity.CENTER
                    isFocusable = true
                    contentDescription = palette.name
                    layoutParams = LinearLayout.LayoutParams(0, dp(88), 1f)
                    setOnClickListener {
                        PalettePrefs.setSelected(this@SettingsActivity, palette.key)
                        AppColors.init(applicationContext)
                        recreate()
                    }
                }
                val circle = android.widget.FrameLayout(this)
                val swatch = View(this)
                val drawable = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                    intArrayOf(palette.gradientStart, palette.gradientEnd)
                ).apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    if (selected) setStroke(dp(2), getColor(R.color.accent2))
                }
                swatch.background = drawable
                circle.addView(swatch, android.widget.FrameLayout.LayoutParams(dp(42), dp(42), android.view.Gravity.CENTER))
                if (selected) {
                    val check = TextView(this).apply {
                        text = "✓"
                        gravity = android.view.Gravity.CENTER
                        textSize = 17f
                        setTextColor(getColor(R.color.cta_text))
                        setTypeface(null, android.graphics.Typeface.BOLD)
                    }
                    circle.addView(check, android.widget.FrameLayout.LayoutParams(dp(42), dp(42), android.view.Gravity.CENTER))
                }
                cell.addView(circle, LinearLayout.LayoutParams(dp(48), dp(48)))
                cell.addView(TextView(this).apply {
                    text = palette.name
                    gravity = android.view.Gravity.CENTER
                    textSize = 11f
                    setTextColor(getColor(R.color.text))
                    setPadding(0, dp(2), 0, 0)
                }, LinearLayout.LayoutParams(-1, dp(24)))
                LiquidGlass.attachPressSpring(cell)
                row.addView(cell)
            }
            repeat(3 - palettes.size) { row.addView(View(this), LinearLayout.LayoutParams(0, dp(88), 1f)) }
            b.paletteSwatches.addView(row)
        }
    }

    private fun render() {
        val reduceMotion = getSharedPreferences("motion", MODE_PRIVATE).getBoolean("reduce", false)
        b.motionValue.setText(if (reduceMotion) R.string.motion_on else R.string.motion_off)
        b.switchMotion.isChecked = reduceMotion
        b.themeValue.text = themeLabels()[ThemeChoice.values.indexOf(AppTheme.selected(this))]
        renderThemeSegments()
        b.folderValue.text = Prefs.destinationLabel(this)
        applyToggle(b.rowAsk, R.drawable.ic_link, R.string.set_ask_title, R.string.set_ask_sub, Prefs.askOnLink(this))
        applyToggle(b.rowClip, R.drawable.ic_paste, R.string.set_clip_title, R.string.set_clip_sub, Prefs.watchClipboard(this))
        applyToggle(b.rowHistory, R.drawable.ic_history, R.string.set_history_title, R.string.set_history_sub, Prefs.keepHistory(this))
        applyToggle(b.rowMp3, R.drawable.ic_music, R.string.set_mp3_title, R.string.set_mp3_sub, Prefs.mp3Default(this))
        applyToggle(b.rowWifiOnly, R.drawable.ic_wifi, R.string.set_wifi_title, R.string.set_wifi_sub, Prefs.wifiOnly(this))
        applyToggle(b.rowEmbedSubs, R.drawable.ic_subs, R.string.set_subs_title, R.string.set_subs_sub, Prefs.embedSubs(this))
        applyToggle(b.rowEmbedThumb, R.drawable.ic_image, R.string.set_thumb_title, R.string.set_thumb_sub, Prefs.embedThumbnail(this))
        applyToggle(b.rowSponsorBlock, R.drawable.ic_shield, R.string.set_sponsor_title, R.string.set_sponsor_sub, Prefs.sponsorBlock(this))
        b.version.text = "Media Grabber v${BuildInfo.version} · vc${BuildInfo.code}"
        b.paletteName.text = PalettePrefs.selected(this).name
    }

    /**
     * Animated on/off switcher: the row owns the tap, the switch mirrors the state.
     *
     * The title and subtitle are passed in rather than baked into `item_toggle.xml`, because the
     * same layout is included eight times. v3.9.2 shipped without setting them at all, so every
     * toggle row rendered as an icon and a switch with no text (issue #23).
     */
    private fun applyToggle(
        row: com.mediahub.grabber.databinding.ItemToggleBinding,
        icon: Int,
        titleRes: Int,
        subtitleRes: Int,
        on: Boolean
    ) {
        val sw = row.rowSwitch
        val label = row.rowTitle
        label.setText(titleRes)
        row.rowSubtitle.setText(subtitleRes)
        row.rowTitle.visibility = android.view.View.VISIBLE
        row.rowSubtitle.visibility = android.view.View.VISIBLE
        sw.isChecked = on
        // accent2 is theme-resolved and AA-safe in both modes (see Palette.kt / AppColors).
        val onTint = AppColors.currentAccent2()
        label.setTextColor(if (on) onTint else getColor(R.color.text))
        val ic = row.rowIcon
        ic.setImageResource(icon)
        ic.imageTintList = android.content.res.ColorStateList.valueOf(
            if (on) onTint else getColor(R.color.muted)
        )
    }

    private fun buildParallelChips() {
        b.parallelChips.removeAllViews()
        val current = Prefs.parallelDownloads(this)
        for (n in 1..10) {
            val chip = TextView(this)
            chip.text = n.toString()
            chip.gravity = android.view.Gravity.CENTER
            chip.textSize = 13f
            chip.setTextColor(getColor(if (n == current) R.color.accent2 else R.color.muted))
            chip.setBackgroundResource(if (n == current) R.drawable.bg_pill_active else R.drawable.bg_pill)
            val lp = LinearLayout.LayoutParams(0, (34 * resources.displayMetrics.density).toInt(), 1f)
            lp.marginEnd = (4 * resources.displayMetrics.density).toInt()
            chip.layoutParams = lp
            LiquidGlass.attachPressSpring(chip)
            chip.setOnClickListener {
                Prefs.setParallelDownloads(this, n)
                buildParallelChips()
            }
            b.parallelChips.addView(chip)
        }
        b.parallelSub.text = when (current) {
            1 -> "One at a time · gentlest on battery"
            in 2..4 -> "$current at once · recommended"
            else -> "$current at once · maximum throughput (40-conn pool)"
        }
    }

    private fun renderDonation() {
        b.donateSub.text = Support.BLURB
        if (Support.hasKoFi) {
            b.btnDonate.visibility = View.VISIBLE
            b.btnDonate.text = "Open ${Support.PROVIDER}"
        } else {
            b.btnDonate.visibility = View.GONE
        }
        val hasTransfer = Support.hasTransfer
        b.transferHeader.visibility = if (hasTransfer) View.VISIBLE else View.GONE
        b.transferHint.visibility = if (hasTransfer) View.VISIBLE else View.GONE
        b.transferHint.text = Support.TRANSFER_HINT
        b.ripValue.text = Support.ripPretty
        b.ccpValue.text = Support.ccpPretty
        b.redotRow.visibility = if (Support.hasRedot) View.VISIBLE else View.GONE
        b.redotValue.text = Support.REDOTPAY_ID
    }

    /** Designed donation popup card that lights up the credentials. */
    private fun showDonationPopup() {
        val view = layoutInflater.inflate(R.layout.dialog_donation_card, null)
        val dlg = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setView(view)
            .setCancelable(true)
            .create()
        (view.findViewById<TextView>(R.id.btnDonationView)).setOnClickListener {
            dlg.dismiss()
            scrollTo(b.ripRow)
            toast("Donation details are shown below")
        }
        (view.findViewById<TextView>(R.id.btnDonationClose)).setOnClickListener { dlg.dismiss() }
        dlg.show()
    }

    /** Designed Telegram community popup card. */
    private fun showTelegramPopup() {
        val view = layoutInflater.inflate(R.layout.dialog_telegram_card, null)
        val dlg = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setView(view)
            .setCancelable(true)
            .create()
        (view.findViewById<TextView>(R.id.btnTelegramJoin)).setOnClickListener {
            dlg.dismiss()
            CommunityLinks.openTelegram(this)
            Prefs.setTelegramPromptDismissed(this, true)
        }
        (view.findViewById<TextView>(R.id.btnTelegramNever)).setOnClickListener {
            dlg.dismiss()
            Prefs.setTelegramPromptDismissed(this, true)
            toast("Telegram invite won't appear again")
        }
        if (Prefs.telegramPromptDismissed(this)) {
            view.findViewById<TextView>(R.id.btnTelegramNever).text = getString(R.string.telegram_never_ask)
        }
        dlg.show()
    }

    private fun copy(label: String, value: String) {
        if (value.isBlank()) { toast("Nothing to copy"); return }
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm.setPrimaryClip(android.content.ClipData.newPlainText(label, value))
        toast("$label copied")
    }

    private fun openDonation() {
        if (!Support.hasKoFi) {
            toast("No donation link configured in support.properties")
            return
        }
        val ok = runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(Support.KOFI_URL)))
        }.isSuccess
        if (!ok) copy("Support link", Support.KOFI_URL)
    }

    private fun renderEngineMode() {
        b.engineModeValue.text = when (Prefs.engineMode(this)) {
            "aria2" -> getString(R.string.engine_aria2)
            "native" -> getString(R.string.engine_builtin)
            else -> getString(R.string.engine_auto)
        }
    }

    private fun showEngineModePicker() {
        val modes = arrayOf("aria2", "native", "auto")
        val labels = arrayOf(
            getString(R.string.engine_aria2),
            getString(R.string.engine_builtin),
            getString(R.string.engine_auto)
        )
        val cur = modes.indexOf(Prefs.engineMode(this)).coerceAtLeast(0)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pref_engine_mode)
            .setSingleChoiceItems(labels, cur) { dialog, idx ->
                Prefs.setEngineMode(this, modes[idx])
                dialog.dismiss()
                renderEngineMode()
                toast(labels[idx])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun renderSpeedTest() {
        val engine = SpeedTest.chosen(this)
        val bps = SpeedTest.lastBps(this)
        b.speedTestResult.text = when {
            engine == null -> "Tap to benchmark aria2c vs built-in engine"
            else -> "Engine: " + (if (engine == SpeedTest.Engine.ARIA2) "aria2c" else "built-in") +
                " · measured ${human(bps)}/s · tap to re-test"
        }
    }

    private fun runSpeedTest() {
        if (testingSpeed) return
        testingSpeed = true
        b.speedTestResult.text = "Benchmarking aria2c vs built-in…"
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { SpeedTest.run(applicationContext) } }
            testingSpeed = false
            res.onSuccess {
                b.speedTestResult.text = it.note
                if (it.winner != null) toast("Selected ${if (it.winner == SpeedTest.Engine.ARIA2) "aria2c" else "built-in"}")
            }.onFailure {
                b.speedTestResult.text = "Benchmark failed — previous engine choice unchanged"
            }
        }
    }

    private fun showEngineInfo() {
        val text = Diag.dump(this)
        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Engine details")
            .setMessage(text)
            .setPositiveButton("Close", null)
            .setNegativeButton("Copy log") { _, _ -> copy("Diagnostic log", text) }
        if (BuildConfig.DEBUG) {
            dialog.setNeutralButton("Run diagnostics") { _, _ -> confirmDeveloperDiagnostics() }
        }
        dialog.show()
    }

    private fun confirmDeveloperDiagnostics() {
        if (!BuildConfig.DEBUG || runningDiagnostics) return
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Developer self-checks")
            .setMessage("Runs local engine initialization, executable, planner, queue-codec, storage and security-policy checks. No media is downloaded or published. This is not the full CI test suite and cannot guarantee that downloads work. First engine setup may take a moment.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Run checks") { _, _ -> runDeveloperDiagnostics() }
            .show()
    }

    private fun runDeveloperDiagnostics() {
        if (!BuildConfig.DEBUG || runningDiagnostics) return
        runningDiagnostics = true
        val progress = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Developer self-checks")
            .setMessage("Running local checks…")
            .setCancelable(false)
            .show()
        lifecycleScope.launch {
            try {
                val report = withContext(Dispatchers.IO) {
                    DeveloperDiagnostics.run(applicationContext)
                }
                if (!isFinishing && !isDestroyed) {
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(this@SettingsActivity)
                        .setTitle("Self-check results")
                        .setMessage(report)
                        .setPositiveButton("Close", null)
                        .setNegativeButton("Copy results") { _, _ -> copy("Developer self-checks", report) }
                        .show()
                }
            } finally {
                runningDiagnostics = false
                progress.dismiss()
            }
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    private fun human(bps: Long): String {
        if (bps <= 0) return "0"
        val units = arrayOf("B/s", "KB/s", "MB/s", "GB/s")
        var v = bps.toDouble(); var i = 0
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        return "%.1f ${units[i]}".format(v)
    }
}
