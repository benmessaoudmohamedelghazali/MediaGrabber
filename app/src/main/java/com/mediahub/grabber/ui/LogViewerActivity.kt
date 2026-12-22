package com.mediahub.grabber.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mediahub.grabber.BuildInfo
import com.mediahub.grabber.Diag
import com.mediahub.grabber.R
import com.mediahub.grabber.engine.LogReporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Non-freezing log viewer for up to 10,000 lines. Uses a RecyclerView (one row per line),
 * so memory stays bounded to visible rows, and performs all file formatting on Dispatchers.IO.
 */
class LogViewerActivity : AppCompatActivity() {

    private val allLines = mutableListOf<String>()
    private val bodyAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val tv = TextView(parent.context).apply {
                textSize = 11.5f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(getColor(R.color.text))
                setTextIsSelectable(false)
                val padH = (10 * resources.displayMetrics.density).toInt()
                val padV = (5 * resources.displayMetrics.density).toInt()
                setPadding(padH, padV, padH, padV)
                minHeight = (22 * resources.displayMetrics.density).toInt()
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setOnLongClickListener { v ->
                    val value = (v as? TextView)?.text?.toString().orEmpty()
                    if (value.isNotEmpty()) {
                        val cm = v.context.getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("log line", value))
                    }
                    true
                }
            }
            return object : RecyclerView.ViewHolder(tv) {}
        }

        override fun getItemCount(): Int = allLines.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            (holder.itemView as TextView).text = allLines[position]
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = getColor(R.color.bg)
        window.navigationBarColor = getColor(R.color.bg)
        setContentView(R.layout.activity_log_viewer)
        findViewById<View>(R.id.logBack).setOnClickListener { finish() }
        val recycler = findViewById<RecyclerView>(R.id.logRecycler)
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.itemAnimator = null
        recycler.adapter = bodyAdapter

        val copyBtn = findViewById<Button>(R.id.logViewerCopy)
        copyBtn.text = getString(R.string.log_copy_all)
        findViewById<Button>(R.id.logViewerShare).text = getString(R.string.log_share_full)
        copyBtn.setOnClickListener {
            copyBtn.isEnabled = false
            lifecycleScope.launch {
                val formatted = withContext(Dispatchers.IO) { Diag.dump(applicationContext) }
                val cm = getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("MediaGrabber log", formatted))
                copyBtn.isEnabled = true
                Toast.makeText(this@LogViewerActivity, getString(R.string.log_copied_fmt), Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.logViewerShare).setOnClickListener {
            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val text = Diag.dump(applicationContext)
                        val file = LogReporter.exportFullLog(applicationContext, text)
                        FileProvider.getUriForFile(
                            this@LogViewerActivity,
                            applicationContext.packageName + ".fileprovider",
                            file
                        )
                    }
                }
                result.onSuccess { uri ->
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "MediaGrabber log (${BuildInfo.version})")
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri("log", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching {
                        startActivity(Intent.createChooser(send, getString(R.string.log_share_full)))
                    }.onFailure {
                        Toast.makeText(this@LogViewerActivity, R.string.log_share_err, Toast.LENGTH_SHORT).show()
                    }
                }.onFailure {
                    Toast.makeText(this@LogViewerActivity, R.string.log_share_err, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { Diag.entries(applicationContext) }
            allLines.clear()
            allLines.addAll(loaded)
            bodyAdapter.notifyDataSetChanged()
            findViewById<TextView>(R.id.logCountText).text =
                getString(R.string.log_count_fmt, allLines.size, com.mediahub.grabber.LineRing.MAX_LOG_LINES)
            if (allLines.isNotEmpty()) {
                findViewById<RecyclerView>(R.id.logRecycler).scrollToPosition(allLines.lastIndex)
            }
        }
    }
}
