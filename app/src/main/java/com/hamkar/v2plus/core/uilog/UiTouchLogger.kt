package com.hamkar.v2plus.core.uilog

import android.app.Activity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.TextView

/**
 * Central tap capture: wraps each activity's [Window.Callback]
 * and, on every touch-up, resolves the deepest visible view under
 * the finger and records it as an ACTION entry (resource name +
 * class + short label). This gives full tap coverage — server
 * rows, drawer items, dialogs, settings rows — without editing
 * every click call site, and the labels are fixed UI identifiers
 * or short button texts, never user data (same rule as
 * Breadcrumbs). Everything is guarded: a logging failure can
 * never affect input dispatch.
 */
object UiTouchLogger {

    fun install(activity: Activity) {
        try {
            // FE-3: tap capture is part of the diagnostic layer —
            // install only while Developer Mode is on (see
            // DiagnosticsGate). Idempotent, so callers may retry on
            // every resume; the wrapper itself re-checks the gate
            // at dispatch time, so turning Developer Mode off stops
            // recording immediately even on an installed wrapper.
            if (!DiagnosticsGate.enabled()) return
            val window = activity.window ?: return
            val original = window.callback ?: return
            if (original is Wrapper) return
            window.callback = Wrapper(original, activity)
        } catch (e: Exception) {
            // ignore
        }
    }

    private class Wrapper(
        private val delegate: Window.Callback,
        private val activity: Activity,
    ) : Window.Callback by delegate {

        override fun dispatchTouchEvent(event: MotionEvent?): Boolean {
            val handled = delegate.dispatchTouchEvent(event)
            try {
                if (event != null && event.actionMasked == MotionEvent.ACTION_UP &&
                    DiagnosticsGate.enabled()
                ) {
                    logTap(event)
                }
            } catch (e: Exception) {
                // ignore
            }
            return handled
        }

        private fun logTap(event: MotionEvent) {
            val decor = activity.window?.decorView ?: return
            val target = deepestAt(decor, event.x.toInt(), event.y.toInt()) ?: return
            // Only interactive views are user acts; taps on empty
            // containers/backgrounds are noise.
            if (!target.isClickable && !target.isLongClickable &&
                target !is android.widget.AdapterView<*>
            ) {
                // RecyclerView rows aren't clickable themselves in
                // every theme; still record row taps via the child.
                if (target.parent !is androidx.recyclerview.widget.RecyclerView) return
            }
            val screen = activity.javaClass.simpleName
            val id = LayoutAudit.idName(target)
            val label = (target as? TextView)?.text?.toString()
                ?.replace('\n', ' ')?.take(24).orEmpty()
            val desc = target.contentDescription?.toString()?.take(24).orEmpty()
            UiLog.action(
                "tap",
                "screen=$screen view=${target.javaClass.simpleName} id=$id" +
                    (if (label.isNotEmpty()) " label='$label'" else "") +
                    (if (desc.isNotEmpty()) " desc='$desc'" else ""),
            )
        }

        private fun deepestAt(view: View, x: Int, y: Int): View? {
            if (view.visibility != View.VISIBLE) return null
            if (x < view.left || x >= view.right || y < view.top || y >= view.bottom) {
                // Coordinates are relative to each parent as we
                // descend; the decor check uses its own frame.
                if (view.parent != null) return null
            }
            if (view is ViewGroup) {
                for (i in view.childCount - 1 downTo 0) {
                    val child = view.getChildAt(i)
                    val hit = deepestAt(child, x - view.left - view.translationX.toInt(),
                        y - view.top - view.translationY.toInt())
                    if (hit != null) return hit
                }
            }
            return view
        }
    }
}
