package com.hamkar.v2plus.core.uilog

/**
 * Pure logic for the advanced UI logging system (no Android
 * dependencies — unit-testable on the JVM).
 *
 * Haruto cannot show Muse the app, and Muse cannot see it: the
 * diagnostic log has to *describe* the UI. This file holds the three
 * analysers that turn raw runtime signals into compact, bounded log
 * lines:
 *
 *  - [FrameStats] aggregates Choreographer frame times per screen
 *    (60 fps budget = 16.7 ms) into counts of dropped / long /
 *    severe frames plus a one-line summary.
 *  - [LayoutAuditor] walks a flattened snapshot of a screen's view
 *    hierarchy and reports visual anomalies: duplicated headers,
 *    unexpected elevation/shadows, overlapping siblings, clipped
 *    views and visible zero-size views.
 *  - [CrashRecord] is the serialisable form of one crash (thread,
 *    stack, recent actions, screen) persisted before the process
 *    dies and re-loaded on the next launch.
 *
 * [BoundedRing] backs every store so the report size stays bounded
 * no matter how long the session runs.
 */

/** Fixed-capacity ring buffer: oldest entries evicted first. */
class BoundedRing<T>(private val capacity: Int) {
    private val items = ArrayDeque<T>(capacity)

    @Synchronized
    fun push(item: T) {
        if (capacity <= 0) return
        while (items.size >= capacity) items.removeFirst()
        items.addLast(item)
    }

    @Synchronized
    fun snapshot(): List<T> = items.toList()

    @Synchronized
    fun clear() = items.clear()

    @Synchronized
    fun size(): Int = items.size
}

/**
 * Frame-time aggregation for one screen/panel.
 *
 * Thresholds follow the 60 fps budget the owner asked to track:
 * a frame over one vsync (16.7 ms) is dropped time, over 50 ms is
 * a visible hitch, over 100 ms is a long frame, and over 250 ms is
 * a freeze worth its own immediate log entry.
 */
class FrameStats(val screen: String) {

    var frames: Int = 0
        private set
    var droppedFrames: Int = 0
        private set
    var longFrames50: Int = 0
        private set
    var longFrames100: Int = 0
        private set
    var severeFrames: Int = 0
        private set
    var worstMs: Long = 0
        private set
    var totalMs: Long = 0
        private set

    private val severeEvents = BoundedRing<String>(MAX_SEVERE_EVENTS)
    private val samples = ArrayList<Long>()
    private var firstAtMs = -1L
    private var lastAtMs = -1L

    /** Record one frame; returns true when the frame is severe (>250 ms). */
    fun add(frameMs: Long, atMs: Long): Boolean {
        if (frameMs < 0) return false
        frames++
        totalMs += frameMs
        if (samples.size < MAX_SAMPLES) samples.add(frameMs)
        if (firstAtMs < 0) firstAtMs = atMs
        lastAtMs = atMs
        if (frameMs > worstMs) worstMs = frameMs
        if (frameMs > FRAME_BUDGET_MS) droppedFrames++
        if (frameMs >= LONG_50_MS) longFrames50++
        if (frameMs >= LONG_100_MS) longFrames100++
        if (frameMs >= SEVERE_MS) {
            severeFrames++
            severeEvents.push("freeze ${frameMs}ms at $atMs on $screen")
            return true
        }
        return false
    }

    fun severeEvents(): List<String> = severeEvents.snapshot()

    /** Wall duration covered by the recorded frames, ms. */
    fun durationMs(): Long =
        if (firstAtMs >= 0 && lastAtMs > firstAtMs) lastAtMs - firstAtMs else 0L

    /** Effective frames per second over the covered duration. */
    fun fps(): Double {
        val d = durationMs()
        return if (d > 0) frames * 1000.0 / d else 0.0
    }

    /** Nearest-rank percentile of recorded frame times, ms. */
    fun percentile(p: Int): Long {
        if (samples.isEmpty()) return 0
        val sorted = samples.sorted()
        val rank = ((p.coerceIn(1, 100) / 100.0) * sorted.size).toInt()
            .coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    /** One compact line, e.g. for panel-hide / pause summaries. */
    fun summaryLine(): String {
        val avg = if (frames > 0) totalMs / frames else 0
        val fpsText = "%.1f".format(java.util.Locale.US, fps())
        return "screen=$screen frames=$frames fps=$fpsText avg=${avg}ms " +
            "p50=${percentile(50)}ms p90=${percentile(90)}ms p99=${percentile(99)}ms " +
            "worst=${worstMs}ms " +
            "dropped(>${FRAME_BUDGET_MS}ms)=$droppedFrames " +
            "long(>=${LONG_50_MS}ms)=$longFrames50 " +
            "long(>=${LONG_100_MS}ms)=$longFrames100 " +
            "severe(>=${SEVERE_MS}ms)=$severeFrames"
    }

    companion object {
        const val FRAME_BUDGET_MS = 17L
        const val LONG_50_MS = 50L
        const val LONG_100_MS = 100L
        const val SEVERE_MS = 250L
        const val MAX_SEVERE_EVENTS = 20
        const val MAX_SAMPLES = 8192
    }
}

/**
 * Clipboard payload cap (copy-crash fix C1): a diagnostic report
 * can reach ~4 MiB of chars — ~8 MB as a UTF-16 Binder parcel,
 * far beyond the ~1 MiB clipboard transaction buffer, which made
 * `ClipboardManager.setPrimaryClip` throw
 * TransactionTooLargeException on both copy paths. The clipboard
 * gets a bounded head+tail with an explicit truncation marker;
 * the full report remains available through share/export (file
 * channel, no Binder size limit).
 */
fun capForClipboard(text: String, maxChars: Int): String {
    if (text.length <= maxChars) return text
    val marker = "\n\n==== TRUNCATED FOR CLIPBOARD: full report is " +
        "${text.length} chars; copy keeps the header/sections and the " +
        "log tail. Use Share/export for the complete report. ====\n\n"
    val headChars = maxChars / 3
    val tailChars = maxChars - headChars - marker.length
    if (tailChars <= 0) return text.take(maxChars)
    return text.take(headChars) + marker + text.takeLast(tailChars)
}

/**
 * De-duplication for layout anomalies: within one screen-show the
 * same anomaly (same key) is reported once, no matter how often
 * the audit re-runs; [reset] is called when a screen is shown
 * again so a recurring defect is reported once per show.
 */
class AnomalyDedup {
    private val seen = HashSet<String>()

    @Synchronized
    fun shouldLog(key: String): Boolean = seen.add(key)

    @Synchronized
    fun reset() = seen.clear()

    @Synchronized
    fun size(): Int = seen.size
}

/** One view, flattened, as the layout auditor sees it. */
data class ViewNodeSnapshot(
    val path: String,
    val className: String,
    val idName: String,
    val text: String,
    val visible: Boolean,
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val parentWidth: Int,
    val parentHeight: Int,
    val parentClassName: String,
    val elevationPx: Float,
    val isCard: Boolean,
    val cardAncestorDepth: Int,
    val headerRole: Boolean,
) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height
}

data class UiAnomaly(val kind: String, val screen: String, val detail: String) {
    fun key(): String = "$screen|$kind|$detail"
    fun line(): String = "UI_ANOMALY kind=$kind screen=$screen $detail"
}

object LayoutAuditor {

    /** Views with these id fragments are designed to overlay others. */
    private val OVERLAY_ID_HINTS = listOf(
        "background", "bg_", "_bg", "overlay", "badge", "scrim", "hero",
        "fab", "foreground", "gradient",
        // Home map card (design D6): one FrameLayout stacks the world
        // map, the centred pin (home_map_pin) and the bottom-start
        // server label chip (home_map_chip) by design. The chip is
        // supposed to lie on top of the map, and with a long server
        // name it also covers part of the decorative pin — that is
        // the designed composition, not a layout collision (device
        // report 2026-12-06, session s-baxfrj: pin x chip overlap
        // 45-63% depending on the selected server's name length).
        "map_pin", "map_chip",
        // The in-app notification banner (Notifier) is a designed
        // transient overlay: it attaches to the decorView at the
        // top of the screen, on top of the hero, by design.
        "notifier",
    )

    /**
     * Framework-internal views that are legitimately zero-size while
     * VISIBLE. The appcompat toolbar's ActionMenuView measures 0 px
     * wide whenever the menu contributes no action items (the
     * Settings and Logs toolbars have none) — that is its normal
     * empty state, not a collapsed control (device report
     * 2026-12-06: ActionMenuView 0x158 on SettingsActivity and
     * LogActivity on every show).
     */
    private val FRAMEWORK_ZERO_SIZE_CLASSES = listOf("ActionMenuView")

    /** Tolerance so sub-pixel rounding never reports a clip. */
    private const val CLIP_TOLERANCE_PX = 4

    /** A sibling overlap counts only when it eats real area. */
    private const val OVERLAP_MIN_FRACTION = 0.20

    fun audit(
        screen: String,
        nodes: List<ViewNodeSnapshot>,
        maxElevationPx: Float,
    ): List<UiAnomaly> {
        val out = ArrayList<UiAnomaly>()
        val visible = nodes.filter { it.visible }

        auditDuplicateHeaders(screen, visible, out)
        auditElevation(screen, visible, maxElevationPx, out)
        auditOverlaps(screen, visible, out)
        auditClipped(screen, visible, out)
        auditZeroSize(screen, visible, out)
        return out
    }

    // (a) Two visible TITLE headers on one screen, or the same
    // title text rendered by two visible views where at least one
    // is a header — the owner's "header is doubled" report.
    //
    // A header-role view only counts when it is (part of) a title
    // bar: a Toolbar, a title TextView, or a header block whose
    // subtree actually renders a title. A block that merely carries
    // the "header" id fragment but holds no title — e.g. the Per-App
    // screen's header_view, which contains only the "Search apps"
    // input under its toolbar — is a sub-header (search/summary),
    // not a second title bar, and must not be flagged: on the
    // owner's phone that pairing (bypass_toolbar + header_view)
    // fired duplicate_header on every Per-App open even though the
    // screen shows exactly one title. Header views nested inside
    // another header view (a title inside a header block) belong to
    // that block's unit, so a block and its own title never count
    // as two headers either.
    private fun auditDuplicateHeaders(
        screen: String,
        visible: List<ViewNodeSnapshot>,
        out: MutableList<UiAnomaly>,
    ) {
        val headers = visible.filter { it.headerRole && it.width > 0 && it.height > 0 }
        val headerPaths = headers.mapTo(HashSet()) { it.path }
        // Unit root of a header view = its highest header-role
        // ancestor (or itself when it has none).
        fun unitRoot(path: String): String {
            var root = path
            var p = path.substringBeforeLast('/', "")
            while (p.isNotEmpty() && p != root) {
                if (p in headerPaths) root = p
                p = p.substringBeforeLast('/', "")
            }
            return root
        }
        val titleUnits = headers
            .groupBy { unitRoot(it.path) }
            .filter { (rootPath, _) ->
                visible.any { node ->
                    (node.path == rootPath || node.path.startsWith("$rootPath/")) &&
                        isTitleBearing(node)
                }
            }
        if (titleUnits.size >= 2) {
            val roots = titleUnits.keys
                .mapNotNull { rootPath -> headers.firstOrNull { it.path == rootPath } }
                .sortedBy { it.path }
            out += UiAnomaly(
                "duplicate_header", screen,
                "count=${roots.size} headers=" +
                    roots.joinToString(",") { "${it.path}[${it.idName}]'${it.text.take(24)}'" },
            )
        }
        val byText = visible
            .filter { it.text.isNotBlank() }
            .groupBy { it.text.trim() }
        for ((text, group) in byText) {
            if (group.size >= 2 && group.any { it.headerRole }) {
                out += UiAnomaly(
                    "duplicate_title_text", screen,
                    "text='${text.take(32)}' count=${group.size} at=" +
                        group.joinToString(",") { it.path },
                )
            }
        }
    }

    /**
     * Does this view render a screen title? A Toolbar always does
     * (its title is a property, not a child snapshot's text). A
     * TextView does when it carries non-blank text. Input fields
     * never do — a search box's content is the user's query (and
     * its hint is not in the snapshot text at all) — and neither do
     * buttons, whose text is an action label (segmented tabs etc.).
     */
    private fun isTitleBearing(node: ViewNodeSnapshot): Boolean {
        if (node.className.contains("Toolbar")) return true
        if (node.text.isBlank()) return false
        if (node.className.contains("EditText")) return false
        if (node.className.contains("Button")) return false
        return node.className.contains("TextView")
    }

    // (b) Elevation beyond the design token scale (the app is
    // Express-flat: tokens are 0dp, home cards 2dp), and nested
    // cards both casting shadows — the "extra shadows" report.
    private fun auditElevation(
        screen: String,
        visible: List<ViewNodeSnapshot>,
        maxElevationPx: Float,
        out: MutableList<UiAnomaly>,
    ) {
        for (node in visible) {
            if (node.elevationPx > maxElevationPx) {
                out += UiAnomaly(
                    "excess_elevation", screen,
                    "view=${node.path}[${node.idName}] elevationPx=${node.elevationPx} " +
                        "max=${maxElevationPx}",
                )
            }
            if (node.isCard && node.elevationPx > 0f && node.cardAncestorDepth >= 0) {
                out += UiAnomaly(
                    "nested_card_shadow", screen,
                    "view=${node.path}[${node.idName}] elevationPx=${node.elevationPx} " +
                        "cardAncestorDepth=${node.cardAncestorDepth}",
                )
            }
        }
    }

    // (c) Partially overlapping siblings that are not designed to
    // overlap. Full containment is skipped (backgrounds/containers)
    // and known overlay ids are skipped.
    private fun auditOverlaps(
        screen: String,
        visible: List<ViewNodeSnapshot>,
        out: MutableList<UiAnomaly>,
    ) {
        val siblings = visible.groupBy { it.path.substringBeforeLast('/', "") }
        for ((_, group) in siblings) {
            if (group.size < 2) continue
            for (i in group.indices) {
                for (j in i + 1 until group.size) {
                    val a = group[i]
                    val b = group[j]
                    if (a.width == 0 || b.width == 0 || a.height == 0 || b.height == 0) continue
                    if (isOverlay(a) || isOverlay(b)) continue
                    val overlapW = minOf(a.right, b.right) - maxOf(a.left, b.left)
                    val overlapH = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
                    if (overlapW <= 0 || overlapH <= 0) continue
                    val smaller = minOf(a.width * a.height, b.width * b.height)
                    if (smaller <= 0) continue
                    val fraction = (overlapW.toDouble() * overlapH) / smaller
                    val contained = fraction >= 0.999
                    if (!contained && fraction >= OVERLAP_MIN_FRACTION) {
                        out += UiAnomaly(
                            "sibling_overlap", screen,
                            "a=${a.path}[${a.idName}] b=${b.path}[${b.idName}] " +
                                "overlap=${(fraction * 100).toInt()}%",
                        )
                    }
                }
            }
        }
    }

    private fun isOverlay(node: ViewNodeSnapshot): Boolean {
        val id = node.idName.lowercase()
        return OVERLAY_ID_HINTS.any { id.contains(it) } ||
            node.className.contains("ImageView") && id.contains("hero")
    }

    // (d) Visible view extending beyond its parent's bounds.
    // Children of scroll containers are supposed to exceed them.
    private fun auditClipped(
        screen: String,
        visible: List<ViewNodeSnapshot>,
        out: MutableList<UiAnomaly>,
    ) {
        for (node in visible) {
            if (node.parentClassName.contains("ScrollView") ||
                node.parentClassName.contains("RecyclerView")
            ) continue
            if (node.parentWidth == 0 || node.parentHeight == 0) continue
            val overRight = node.right - node.parentWidth
            val overBottom = node.bottom - node.parentHeight
            if (node.left < -CLIP_TOLERANCE_PX || node.top < -CLIP_TOLERANCE_PX ||
                overRight > CLIP_TOLERANCE_PX || overBottom > CLIP_TOLERANCE_PX
            ) {
                out += UiAnomaly(
                    "out_of_parent_bounds", screen,
                    "view=${node.path}[${node.idName}] bounds=${node.left},${node.top}-" +
                        "${node.right},${node.bottom} parent=${node.parentWidth}x${node.parentHeight}",
                )
            }
        }
    }

    // (e) Visible but zero-size (spacers/guidelines excluded).
    private fun auditZeroSize(
        screen: String,
        visible: List<ViewNodeSnapshot>,
        out: MutableList<UiAnomaly>,
    ) {
        for (node in visible) {
            if (node.width > 0 && node.height > 0) continue
            val cls = node.className
            if (cls.contains("Space") || cls.contains("Guideline")) continue
            if (FRAMEWORK_ZERO_SIZE_CLASSES.any { cls.contains(it) }) continue
            if (node.idName.contains("spacer")) continue
            out += UiAnomaly(
                "visible_zero_size", screen,
                "view=${node.path}[${node.idName}] class=$cls size=${node.width}x${node.height}",
            )
        }
    }
}

/**
 * Serialisable crash record. Format is a tiny line protocol so a
 * record written by a dying process can be parsed on the next
 * launch without any JSON dependency:
 *
 *   V2PLUS-CRASH v1
 *   timeMs=<n>
 *   thread=<name>
 *   screen=<screen>
 *   exception=<class>: <message>
 *   actions=<n>
 *   A <action line>            (n lines)
 *   stack:
 *   <stack lines, \-escaped>
 *   END
 */
data class CrashRecord(
    val timeMs: Long,
    val thread: String,
    val screen: String,
    val exception: String,
    val stack: String,
    val actions: List<String>,
) {
    fun serialize(): String {
        val sb = StringBuilder()
        sb.append(HEADER).append('\n')
        sb.append("timeMs=").append(timeMs).append('\n')
        sb.append("thread=").append(thread.replace('\n', ' ')).append('\n')
        sb.append("screen=").append(screen.replace('\n', ' ')).append('\n')
        sb.append("exception=").append(exception.replace('\n', ' ')).append('\n')
        sb.append("actions=").append(actions.size).append('\n')
        for (action in actions) sb.append("A ").append(action.replace('\n', ' ')).append('\n')
        sb.append("stack:\n")
        sb.append(stack.replace("\\", "\\\\").replace("\n", "\\n")).append('\n')
        sb.append("END")
        return sb.toString()
    }

    /** First log-friendly line: when/where/what, no stack. */
    fun headline(): String =
        "crash on thread=$thread screen=$screen exception=$exception actions=${actions.size}"

    companion object {
        const val HEADER = "V2PLUS-CRASH v1"

        fun parse(text: String): CrashRecord? {
            val start = text.indexOf(HEADER)
            if (start < 0) return null
            val body = text.substring(start)
            val end = body.indexOf("\nEND")
            val block = if (end >= 0) body.substring(0, end) else body
            var timeMs = 0L
            var thread = "?"
            var screen = "?"
            var exception = "?"
            var actionCount = 0
            val actions = ArrayList<String>()
            val stackLines = ArrayList<String>()
            var inStack = false
            for (line in block.lineSequence()) {
                when {
                    inStack -> stackLines += line
                    line.startsWith("timeMs=") -> timeMs = line.drop(7).toLongOrNull() ?: 0L
                    line.startsWith("thread=") -> thread = line.drop(7)
                    line.startsWith("screen=") -> screen = line.drop(7)
                    line.startsWith("exception=") -> exception = line.drop(10)
                    line.startsWith("actions=") -> actionCount = line.drop(8).toIntOrNull() ?: 0
                    line.startsWith("A ") -> actions += line.drop(2)
                    line == "stack:" -> inStack = true
                }
            }
            if (actions.size > actionCount && actionCount > 0) {
                // Defensive: never trust the count over the payload.
            }
            // Unescape in reverse order of serialize(): park real
            // backslashes behind a placeholder so an escaped "\n"
            // is not confused with a literal backslash + n.
            val stack = stackLines.joinToString("\n")
                .replace("\\\\", "\u0001")
                .replace("\\n", "\n")
                .replace("\u0001", "\\")
            return CrashRecord(timeMs, thread, screen, exception, stack, actions)
        }

        /** The last crash block inside a larger file text, if any. */
        fun lastIn(text: String): CrashRecord? {
            val idx = text.lastIndexOf(HEADER)
            if (idx < 0) return null
            return parse(text.substring(idx))
        }
    }
}
