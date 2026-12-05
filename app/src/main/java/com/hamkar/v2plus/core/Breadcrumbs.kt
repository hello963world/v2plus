package com.hamkar.v2plus.core

/**
 * Last-interaction breadcrumb trail for crash diagnostics.
 *
 * The uncaught-exception handler can only report *where* a crash
 * happened (the stack trace); when a user reports "it crashes when
 * I tap things", the equally important half is *what they tapped
 * last*. Key interaction points (screen entries, bottom-navigation
 * and drawer selections, the connect FAB) record a short label here,
 * and [com.hamkar.v2plus.core.CrashLog] appends the trail plus a
 * connection-state snapshot to every crash report.
 *
 * Deliberately tiny and allocation-light: a bounded ring of strings
 * behind one lock, no Android dependencies (unit-testable on the
 * JVM), and every entry point swallows its own failures — a
 * breadcrumb must never become a crash source itself. Labels are
 * fixed UI identifiers, never user data (no tokens, no server
 * addresses); the selected server *name* is the only free-form
 * value, matching what the notification already displays.
 */
object Breadcrumbs {

    private const val MAX_EVENTS = 16

    private val lock = Any()
    private val events = ArrayDeque<String>(MAX_EVENTS)

    /** Simple class name of the most recently resumed activity. */
    @Volatile
    var currentScreen: String = "unknown"
        private set

    fun enterScreen(screen: String) {
        try {
            currentScreen = screen
            record("screen:$screen")
        } catch (e: Exception) {
            // Never throw into lifecycle dispatch.
        }
    }

    fun record(action: String) {
        try {
            synchronized(lock) {
                if (events.size >= MAX_EVENTS) events.removeFirst()
                events.addLast(action)
            }
        } catch (e: Exception) {
            // Never throw into a click handler.
        }
    }

    /** Most recent action label, or "-" when nothing recorded yet. */
    fun latest(): String = try {
        synchronized(lock) { events.lastOrNull() ?: "-" }
    } catch (e: Exception) {
        "-"
    }

    /** Whole trail, oldest first, for the crash report context line. */
    fun snapshot(): String = try {
        synchronized(lock) {
            if (events.isEmpty()) "-" else events.joinToString(" > ")
        }
    } catch (e: Exception) {
        "-"
    }

    /** Test-only reset (production code never clears the trail). */
    fun clearForTest() {
        synchronized(lock) { events.clear() }
        currentScreen = "unknown"
    }
}
