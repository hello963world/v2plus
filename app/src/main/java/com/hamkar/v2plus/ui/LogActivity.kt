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
import androidx.core.content.ContextCompat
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

    // Live-tail batching: while connected the core can emit many
    // debug lines per second; one runOnUiThread + notify + smooth
    // scroll per entry froze the UI. Entries are queued and flushed
    // at most every 150 ms as a single range insert.
    private val pendingEntries = ArrayList<LogEntry>()
    private val flushHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var flushScheduled = false
    private val flushRunnable = Runnable {
        flushScheduled = false
        if (pendingEntries.isEmpty()) return@Runnable
        val batch = ArrayList(pendingEntries)
        pendingEntries.clear()
        val layoutManager = list.layoutManager as? LinearLayoutManager
        val nearBottom = layoutManager == null ||
            layoutManager.findLastVisibleItemPosition() >= adapter.itemCount - 3
        adapter.addAll(batch)
        updateEmptyState()
        if (nearBottom && adapter.itemCount > 0) {
            list.scrollToPosition(adapter.itemCount - 1)
        }
    }

    private val listener: (LogEntry) -> Unit = { entry ->
        if (!paused && matches(entry)) {
            runOnUiThread {
                pendingEntries.add(entry)
                if (!flushScheduled) {
                    flushScheduled = true
                    flushHandler.postDelayed(flushRunnable, 150L)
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
        adapter = LogAdapter(this, AppState.isDarkMode)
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
                    // Debounce: refresh() filters the whole ring
                    // buffer; per-keystroke was visible jank.
                    flushHandler.removeCallbacks(searchRunnable)
                    flushHandler.postDelayed(searchRunnable, 200L)
                }
                override fun afterTextChanged(s: Editable?) = Unit
            }
        )

        val pauseButton = findViewById<MaterialButton>(R.id.log_pause)
        pauseButton.setOnClickListener {
            paused = !paused
            pauseButton.text = if (paused) getString(R.string.logs_resume) else getString(R.string.logs_pause)
            pauseButton.setIconResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
            if (!paused) refresh()
        }

        findViewById<MaterialButton>(R.id.log_copy_report).setOnClickListener {
            // Report build reads/redacts the log tail; keep it off
            // the main thread so the tap never freezes the UI.
            Thread {
                val report = DiagnosticReport.build(this)
                runOnUiThread {
                    copyToClipboard(getString(R.string.logs_diagnostic_report), report)
                    Toast.makeText(this, R.string.logs_report_copied, Toast.LENGTH_SHORT).show()
                }
            }.start()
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
        flushHandler.removeCallbacks(flushRunnable)
        AppLog.removeListener(listener)
        super.onDestroy()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private val searchRunnable = Runnable { refresh() }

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

    private var emptyView: View? = null

    private fun updateEmptyState() {
        val view = emptyView ?: findViewById<View>(R.id.log_empty).also { emptyView = it }
        view.visibility = if (adapter.itemCount == 0) View.VISIBLE else View.GONE
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun shareReport() {
        Thread {
        try {
            val dir = File(cacheDir, "logs").apply { mkdirs() }
            val file = File(dir, "v2plus-diagnostic-report.txt")
            file.writeText(DiagnosticReport.build(this))
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, getString(R.string.logs_diagnostic_report))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runOnUiThread {
                startActivity(Intent.createChooser(intent, getString(R.string.logs_share_report)))
            }
        } catch (e: Exception) {
            AppLog.e("Logs", "share report failed", e)
            runOnUiThread {
                Toast.makeText(this, getString(R.string.logs_share_failed, e.message), Toast.LENGTH_LONG).show()
            }
        }
        }.start()
    }

    private class LogAdapter(context: Context, dark: Boolean) :
        RecyclerView.Adapter<LogAdapter.Holder>() {

        private val items = ArrayList<LogEntry>()

        fun setAll(entries: List<LogEntry>) {
            items.clear()
            items.addAll(entries)
            notifyDataSetChanged()
        }

        fun addAll(entries: List<LogEntry>) {
            val start = items.size
            items.addAll(entries)
            notifyItemRangeInserted(start, entries.size)
            // Cap the viewer list: unbounded growth made every
            // layout/scroll pass more expensive the longer it ran.
            if (items.size > MAX_ITEMS) {
                val excess = items.size - MAX_ITEMS
                items.subList(0, excess).clear()
                notifyItemRangeRemoved(0, excess)
            }
        }

        companion object {
            private const val MAX_ITEMS = 1000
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

        // Precomputed once from semantic color tokens (colors.xml),
        // the same tokens the filter chips resolve via theme attrs.
        private val levelColors: IntArray = intArrayOf(
            R.color.log_verbose_dark, R.color.log_debug_dark,
            R.color.log_info_dark, R.color.log_warn_dark, R.color.log_error_dark,
        ).let { darkIds ->
            val ids = if (dark) darkIds else intArrayOf(
                R.color.log_verbose_light, R.color.log_debug_light,
                R.color.log_info_light, R.color.log_warn_light, R.color.log_error_light,
            )
            IntArray(ids.size) { ContextCompat.getColor(context, ids[it]) }
        }

        private fun colorFor(level: LogLevel): Int = levelColors[level.ordinal]

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val text: TextView = view.findViewById(R.id.log_entry_text)
            val levelBar: View = view.findViewById(R.id.log_level_bar)
        }
    }
}
