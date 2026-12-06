package com.hamkar.v2plus.core.uilog

import com.hamkar.v2plus.data.SettingsStore

/**
 * FE-3 gate (frontend review 2026-12-05): the diagnostic UI layer —
 * the post-layout [LayoutAudit] walk and the [UiTouchLogger] tap
 * capture — runs only while Developer Mode is on (the same
 * [SettingsStore.developerMode] flag that gates the Logs UI,
 * default off). Normal users pay no view-tree walk per screen-show
 * and generate no interaction breadcrumbs; the owner enables
 * Developer Mode and the layer is live from the next activity
 * resume, with no app restart.
 *
 * FrameStats/JankMonitor are deliberately NOT gated here: their
 * aggregate counters have an explicit battery contract (foreground
 * only, 60 s window per resume — see JankMonitor) and the audit
 * recommendation was to keep them always-on.
 *
 * The flag is read fresh on every call, so toggling Developer Mode
 * in Settings starts/stops the layer live: [LayoutAudit.schedule]
 * and [UiTouchLogger.install] become no-ops while off, and an
 * already-installed touch wrapper stops recording the moment the
 * flag turns off (checked again at dispatch time).
 */
object DiagnosticsGate {

    fun enabled(): Boolean = try {
        SettingsStore.developerMode
    } catch (e: Exception) {
        // A gate failure must close the diagnostic layer, never
        // break the screen it would have observed.
        false
    }
}
