package com.hamkar.v2plus.types

import android.graphics.drawable.Drawable
import java.io.Serializable

/** Serializable mirror of [InstalledApp] (drawables cannot be serialized). */
class InstalledAppSerialized(
    var appName: String,
    var packageName: String,
    /** 0 = direct (excluded from the tunnel), 1 = proxy (routed through it). */
    var mode: Int,
) : Serializable {

    companion object {
        private const val serialVersionUID: Long = 7690243095477735813L
    }
}

/** An installed launcher app shown on the per-app tunneling screen. */
class InstalledApp(
    var appName: String,
    var packageName: String,
    var mode: Int,
    var icon: Drawable?,
)
