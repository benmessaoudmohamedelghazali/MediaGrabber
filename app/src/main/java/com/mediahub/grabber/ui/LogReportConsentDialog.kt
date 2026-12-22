package com.mediahub.grabber.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mediahub.grabber.BuildInfo
import com.mediahub.grabber.Diag
import com.mediahub.grabber.R
import com.mediahub.grabber.engine.LogReporter
import kotlinx.coroutines.launch

/**
 * Shows the locally redacted log report and sends it only after an explicit Send tap.
 *
 * Designed for up to 10,000 retained lines: the dialog TextView renders only a bounded
 * `preview` excerpt (never megabytes in one text node), while Copy all, Open full log
 * (RecyclerView viewer) and Share .txt operate on the complete redacted log on IO threads.
 */
object LogReportConsentDialog {

    private fun shareable(activity: AppCompatActivity): Boolean =
        !activity.isFinishing && !activity.isDestroyed

    fun show(activity: AppCompatActivity, note: String = "") {
        if (!LogReporter.isConfigured || activity.isFinishing || activity.isDestroyed) return
        Toast.makeText(activity, R.string.log_preparing, Toast.LENGTH_SHORT).show()
        activity.lifecycleScope.launch prepare@{
            val prepared = LogReporter.prepareReport(activity.applicationContext, note)
            if (!shareable(activity)) return@prepare
            prepared.onFailure {
                Toast.makeText(activity, R.string.push_logs_fail, Toast.LENGTH_SHORT).show()
            }.onSuccess { report ->
                val density = activity.resources.displayMetrics.density
                fun dp(v: Int) = (v * density).toInt()
                val fg = activity.getColor(com.mediahub.grabber.R.color.text)
                val accent = com.mediahub.grabber.AppColors.currentAccent2()

                val info = TextView(activity).apply {
                    text = activity.getString(R.string.push_logs_confirm)
                    textSize = 13f
                    setTextColor(fg)
                }
                // ScrollingMovementMethod + fixed maxHeight keeps huge TextViews off the main-thread layout pass.
                val preview = TextView(activity).apply {
                    text = report.preview
                    textSize = 11f
                    typeface = android.graphics.Typeface.MONOSPACE
                    setTextColor(fg)
                    maxLines = 14
                    isVerticalScrollBarEnabled = true
                    movementMethod = ScrollingMovementMethod.getInstance()
                    background = GradientDrawable().apply {
                        setColor(0x14000000)
                        cornerRadius = dp(10).toFloat()
                    }
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                }

                fun copyAll() {
                    activity.lifecycleScope.launch copy@{
                        val all = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            Diag.dump(activity.applicationContext)
                        }
                        if (!shareable(activity)) return@copy
                        val cm = activity.getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("MediaGrabber log", all))
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.log_copied_fmt),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }

                fun shareAll() {
                    activity.lifecycleScope.launch share@{
                        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching {
                                val text = Diag.dump(activity.applicationContext)
                                val file = LogReporter.exportFullLog(activity.applicationContext, text)
                                FileProvider.getUriForFile(
                                    activity,
                                    activity.applicationContext.packageName + ".fileprovider",
                                    file
                                )
                            }
                        }
                        if (!shareable(activity)) return@share
                        result.onSuccess { uri ->
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "MediaGrabber log (${BuildInfo.version})")
                                putExtra(Intent.EXTRA_STREAM, uri)
                                clipData = ClipData.newRawUri("log", uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            runCatching {
                                activity.startActivity(Intent.createChooser(send, activity.getString(R.string.log_share_full)))
                            }.onFailure {
                                Toast.makeText(activity, R.string.log_share_err, Toast.LENGTH_SHORT).show()
                            }
                        }.onFailure {
                            Toast.makeText(activity, R.string.log_share_err, Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                fun openViewer() {
                    if (!shareable(activity)) return
                    activity.startActivity(Intent(activity, LogViewerActivity::class.java))
                }

                val buttonsRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(8), dp(20), dp(4))
                }
                val topRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                val btnCopy = Button(activity).apply {
                    text = activity.getString(R.string.log_copy_all)
                    textSize = 12f
                    isAllCaps = false
                    setTextColor(accent)
                }
                val btnOpen = Button(activity).apply {
                    text = activity.getString(R.string.log_open_viewer)
                    textSize = 12f
                    isAllCaps = false
                    setTextColor(accent)
                }
                topRow.addView(btnCopy, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(6) })
                topRow.addView(btnOpen, LinearLayout.LayoutParams(0, dp(46), 1f))
                val btnShare = Button(activity).apply {
                    text = activity.getString(R.string.log_share_full)
                    textSize = 12f
                    isAllCaps = false
                    setTextColor(accent)
                }
                btnCopy.setOnClickListener { copyAll() }
                btnOpen.setOnClickListener { openViewer() }
                btnShare.setOnClickListener { shareAll() }
                buttonsRow.addView(topRow)
                buttonsRow.addView(btnShare, LinearLayout.LayoutParams(-1, dp(46)))

                val root = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                }
                info.setPadding(dp(20), dp(12), dp(20), dp(6))
                root.addView(info)
                val previewWrap = android.widget.FrameLayout(activity).apply {
                    setPadding(dp(20), dp(4), dp(20), dp(4))
                }
                previewWrap.addView(preview, android.widget.FrameLayout.LayoutParams(-1, dp(220)))
                root.addView(previewWrap)
                root.addView(buttonsRow)

                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.pref_push_logs)
                    .setView(root)
                    .setPositiveButton(R.string.action_send) { _, _ ->
                        Toast.makeText(activity, R.string.push_logs_sending, Toast.LENGTH_SHORT).show()
                        activity.lifecycleScope.launch send@{
                            val result = LogReporter.submitReport(report)
                            if (!shareable(activity)) return@send
                            val message = if (result.isSuccess) R.string.push_logs_ok else R.string.push_logs_fail
                            Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton(R.string.action_cancel, null)
                    .show()
            }
        }
    }
}
