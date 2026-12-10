package com.mediahub.grabber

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
        LiquidGlass.attachPressSpring(
            b.back, b.rowFolder, b.rowFolderReset, b.rowAsk, b.rowClip,
            b.rowHistory, b.rowMp3, b.rowWifiOnly, b.rowEmbedSubs, b.rowEmbedThumb,
            b.rowSponsorBlock, b.rowCache, b.rowEngine, b.rowEngineMode, b.rowSpeedTest, b.rowPushLogs, b.rowTelegram, b.rowCheckUpdates, b.btnDonate
        )
        // The search field itself must stay sharp: RenderEffect blurs the whole
        // subtree, including the hint and the text the user is typing.
        LiquidGlass.entranceFadeSlide(b.settingsSearch, 60L)

        b.rowMotion.setOnClickListener {
            val sp = getSharedPreferences("motion", MODE_PRIVATE)
            sp.edit().putBoolean("reduce", !sp.getBoolean("reduce", false)).apply()
            render()
        }
        b.rowTheme.setOnClickListener { showThemePicker() }
        b.rowTransferInfo.setOnClickListener {
            val parallel = Prefs.parallelDownloads(this)
            val connections = if (parallel == 1) 16 else (40 / parallel).coerceIn(4, 16)
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.transfer_title)
                .setMessage(getString(R.string.transfer_details, connections, parallel))
                .setPositiveButton(android.R.string.ok, null).show()
        }
        b.back.setOnClickListener { finish() }
        b.rowFolder.setOnClickListener { pickFolder.launch(null) }
        b.rowFolderReset.setOnClickListener {
            Prefs.setTree(this, null, "")
            render()
            toast("Back to Gallery")
        }
        b.rowAsk.setOnClickListener { Prefs.setAskOnLink(this, !Prefs.askOnLink(this)); render() }
        b.rowClip.setOnClickListener {
            Prefs.setWatchClipboard(this, !Prefs.watchClipboard(this)).also {
                if (!Prefs.watchClipboard(this)) {
                    ClipWatch.stop(this)
                    ClipWatch.dismiss(this)
                }
            }
            render()
        }
        b.rowHistory.setOnClickListener { Prefs.setKeepHistory(this, !Prefs.keepHistory(this)); render() }
        b.rowMp3.setOnClickListener { Prefs.setMp3Default(this, !Prefs.mp3Default(this)); render() }
        b.rowWifiOnly.setOnClickListener { Prefs.setWifiOnly(this, !Prefs.wifiOnly(this)); render() }
        b.rowEmbedSubs.setOnClickListener { Prefs.setEmbedSubs(this, !Prefs.embedSubs(this)); render() }
        b.rowEmbedThumb.setOnClickListener { Prefs.setEmbedThumbnail(this, !Prefs.embedThumbnail(this)); render() }
        b.rowSponsorBlock.setOnClickListener { Prefs.setSponsorBlock(this, !Prefs.sponsorBlock(this)); render() }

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
        b.rowTelegram.setOnClickListener {
            CommunityLinks.openTelegram(this)
        }
        b.rowCheckUpdates.setOnClickListener { checkUpdates() }
        b.version.setOnClickListener { checkUpdates() }

        b.btnDonate.setOnClickListener { openDonation() }
        b.btnCopyRip.setOnClickListener { copy("RIP", Support.RIP) }
        b.btnCopyCcp.setOnClickListener { copy("CCP + clé", Support.ccpPretty) }
        b.btnCopyRedot.setOnClickListener { copy("RedotPay UID", Support.REDOTPAY_ID) }
        buildParallelChips()
        b.rowEngineMode.setOnClickListener { showEngineModePicker() }
        b.rowSpeedTest.setOnClickListener { runSpeedTest() }
        renderEngineMode()
        renderSpeedTest()
        renderDonation()
        render()
        setupDiscovery()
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
        // Snapshot labels, not dynamic On/Off values; search does not change any stored preference.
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
                    b.settingsScroll.post { b.settingsScroll.smoothScrollTo(0, target.top); target.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED) }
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
                AppTheme.choose(this, ThemeChoice.values[index])
                render()
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun render() {
        b.motionValue.setText(if (getSharedPreferences("motion", MODE_PRIVATE).getBoolean("reduce", false)) R.string.motion_on else R.string.motion_off)

        b.themeValue.text = themeLabels()[ThemeChoice.values.indexOf(AppTheme.selected(this))]
        b.folderValue.text = Prefs.destinationLabel(this)
        switch(b.askIcon, b.askLabel, Prefs.askOnLink(this))
        switch(b.clipIcon, b.clipLabel, Prefs.watchClipboard(this))
        switch(b.historyIcon, b.historyLabel, Prefs.keepHistory(this))
        switch(b.mp3Icon, b.mp3Label, Prefs.mp3Default(this))
        switch(b.wifiIcon, b.wifiLabel, Prefs.wifiOnly(this))
        switch(b.subsIcon, b.subsLabel, Prefs.embedSubs(this))
        switch(b.thumbIcon, b.thumbLabel, Prefs.embedThumbnail(this))
        switch(b.sponsorIcon, b.sponsorLabel, Prefs.sponsorBlock(this))
        b.version.text = "Media Grabber v${BuildInfo.version} · vc${BuildInfo.code}"
    }

    private fun switch(icon: ImageView, label: TextView, on: Boolean) {
        icon.setImageResource(if (on) R.drawable.ic_radio_on else R.drawable.ic_radio_off)
        label.text = if (on) "On" else "Off"
        label.setTextColor(getColor(if (on) R.color.accent2 else R.color.muted))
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
}
