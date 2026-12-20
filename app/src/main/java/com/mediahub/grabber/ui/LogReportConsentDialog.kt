package com.mediahub.grabber.ui

import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mediahub.grabber.R
import com.mediahub.grabber.engine.LogReporter
import kotlinx.coroutines.launch

/** Shows the locally redacted report and sends it only after an explicit Send tap. */
object LogReportConsentDialog {

    fun show(activity: AppCompatActivity, note: String = "") {
        if (!LogReporter.isConfigured || activity.isFinishing || activity.isDestroyed) return
        activity.lifecycleScope.launch prepare@{
            val prepared = LogReporter.prepareReport(activity.applicationContext, note)
            if (activity.isFinishing || activity.isDestroyed) return@prepare
            prepared.onFailure {
                Toast.makeText(activity, R.string.push_logs_fail, Toast.LENGTH_SHORT).show()
            }.onSuccess { report ->
                val density = activity.resources.displayMetrics.density
                val preview = TextView(activity).apply {
                    text = activity.getString(R.string.push_logs_confirm) + "\n\n" + report.preview
                    textSize = 12f
                    setTextIsSelectable(true)
                    setPadding((20 * density).toInt(), (8 * density).toInt(), (20 * density).toInt(), (8 * density).toInt())
                }
                val scroll = ScrollView(activity).apply { addView(preview) }
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.pref_push_logs)
                    .setView(scroll)
                    .setPositiveButton(R.string.action_send) { _, _ ->
                        Toast.makeText(activity, R.string.push_logs_sending, Toast.LENGTH_SHORT).show()
                        activity.lifecycleScope.launch send@{
                            val result = LogReporter.submitReport(report)
                            if (activity.isFinishing || activity.isDestroyed) return@send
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
