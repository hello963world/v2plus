package com.hamkar.v2plus.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.log.AppLog
import com.hamkar.v2plus.core.log.DiagnosticReport
import com.hamkar.v2plus.core.log.LogEntry
import com.hamkar.v2plus.core.log.LogLevel
import java.io.File

/**
 * Log viewer (English UI): live tail with level colors, level filter
 * chips, tag/message search, pause/resume, clear, copy-all,
 * copy-diagnostic-report and share/export. Everything shown or
 * exported is already redacted by the logger.
 */
class LogActivity : AppCompatActivity() {

    private lateinit var adapter: LogAdapter
    private lateinit var list: RecyclerView
    private var minLevel: LogLevel = LogLevel.VERBOSE
    private var query: String = ""
    private var paused: Boolean = false

    private val listener: (LogEntry) -> Unit = { entry ->
        if (!paused && matches(entry)) {
            runOnUiThread {
                val layoutManager = list.layoutManager as? LinearLayoutManager
                val nearBottom = layoutManager == null ||
                    layoutManager.findLastVisibleItemPosition() >= adapter.itemCount - 3
                adapter.add(entry)
                updateEmptyState()
                if (nearBottom && adapter.itemCount > 0) {
                    if (Motion.animationsEnabled(this@LogActivity)) {
                        list.smoothScrollToPosition(adapter.itemCount - 1)
                    } else {
                        list.scrollToPosition(adapter.itemCount - 1)
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(
            if (AppState.isDarkMode) R.style.Theme_V2PLUS_Dark
            else R.style.Theme_V2PLUS
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_logs)
        applyEdgeToEdge()
        with(Motion) { applyWindowMotion() }

        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(R.id.logs_toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        list = findViewById(R.id.log_list)
        adapter = LogAdapter(AppState.isDarkMode)
        list.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        with(Motion) { list.configureSmoothMotion() }
        list.adapter = adapter
        refresh()

        findViewById<ChipGroup>(R.id.log_level_chips).setOnCheckedStateChangeListener { _, ids ->
            minLevel = when (ids.firstOrNull()) {
                R.id.chip_debug -> LogLevel.DEBUG
                R.id.chip_info -> LogLevel.INFO
                R.id.chip_warn -> LogLevel.WARN
                R.id.chip_error -> LogLevel.ERROR
                else -> LogLevel.VERBOSE
            }
            refresh()
        }

        findViewById<TextInputEditText>(R.id.log_search).addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    query = s?.toString().orEmpty().trim().lowercase()
                    refresh()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            }
        )

        val pauseButton = findViewById<MaterialButton>(R.id.log_pause)
        pauseButton.setOnClickListener {
            paused = !paused
            pauseButton.text = if (paused) "Resume" else "Pause"
            pauseButton.setIconResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
            if (!paused) refresh()
        }

        findViewById<MaterialButton>(R.id.log_copy_report).setOnClickListener {
            copyToClipboard("V2PLUS diagnostic report", DiagnosticReport.build(this))
            Toast.makeText(this, "Diagnostic report copied", Toast.LENGTH_SHORT).show()
        }

        findViewById<MaterialButton>(R.id.log_share).setOnClickListener { shareReport() }

        findViewById<MaterialButton>(R.id.log_clear).setOnClickListener {
            AppLog.clear()
            refresh()
        }

        AppLog.addListener(listener)
        AppLog.i("Logs", "log viewer opened (${adapter.itemCount} entries shown)")
    }

    override fun onDestroy() {
        AppLog.removeListener(listener)
        super.onDestroy()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun matches(entry: LogEntry): Boolean {
        if (entry.level.priority < minLevel.priority) return false
        if (query.isEmpty()) return true
        return entry.tag.lowercase().contains(query) ||
            entry.message.lowercase().contains(query)
    }

    private fun refresh() {
        adapter.setAll(AppLog.snapshot().filter { matches(it) })
        updateEmptyState()
        if (adapter.itemCount > 0) list.scrollToPosition(adapter.itemCount - 1)
    }

    private fun updateEmptyState() {
        findViewById<View>(R.id.log_empty).visibility =
            if (adapter.itemCount == 0) View.VISIBLE else View.GONE
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun shareReport() {
        try {
            val dir = File(cacheDir, "logs").apply { mkdirs() }
            val file = File(dir, "v2plus-diagnostic-report.txt")
            file.writeText(DiagnosticReport.build(this))
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "V2PLUS diagnostic report")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Share diagnostic report"))
        } catch (e: Exception) {
            AppLog.e("Logs", "share report failed", e)
            Toast.makeText(this, "Share failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private class LogAdapter(private val dark: Boolean) :
        RecyclerView.Adapter<LogAdapter.Holder>() {

        private val items = ArrayList<LogEntry>()

        fun setAll(entries: List<LogEntry>) {
            items.clear()
            items.addAll(entries)
            notifyDataSetChanged()
        }

        fun add(entry: LogEntry) {
            items.add(entry)
            notifyItemInserted(items.size - 1)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_log_entry, parent, false)
            return Holder(view)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = items[position]
            holder.text.text = entry.format()
            holder.text.setTextColor(colorFor(entry.level))
            holder.levelBar.setBackgroundColor(colorFor(entry.level))
        }

        override fun getItemCount(): Int = items.size

        private fun colorFor(level: LogLevel): Int = when (level) {
            LogLevel.VERBOSE -> if (dark) Color.parseColor("#9E9E9E") else Color.parseColor("#757575")
            LogLevel.DEBUG -> if (dark) Color.parseColor("#90CAF9") else Color.parseColor("#1565C0")
            LogLevel.INFO -> if (dark) Color.parseColor("#A5D6A7") else Color.parseColor("#2E7D32")
            LogLevel.WARN -> if (dark) Color.parseColor("#FFCC80") else Color.parseColor("#E65100")
            LogLevel.ERROR -> if (dark) Color.parseColor("#EF9A9A") else Color.parseColor("#C62828")
        }

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val text: TextView = view.findViewById(R.id.log_entry_text)
            val levelBar: View = view.findViewById(R.id.log_level_bar)
        }
    }
}
