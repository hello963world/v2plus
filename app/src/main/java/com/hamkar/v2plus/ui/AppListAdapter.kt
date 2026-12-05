package com.hamkar.v2plus.ui

import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.types.InstalledApp
import java.util.concurrent.Executors

/**
 * Per-app tunneling list adapter (the original u4.c). Toggling a radio
 * writes the mode into both the live [InstalledApp] and its serialized
 * mirror in AppState (matched by package name, so search filtering can
 * never write a mode onto the wrong app); PerAppTunnelingActivity
 * persists the mirror.
 *
 * Icons are loaded lazily per visible row on a background thread with
 * an in-memory cache and a fallback icon: decoding every installed
 * app's icon up front on the main thread (the original behavior) is
 * what made this screen jank/OOM/crash on open with hundreds of apps.
 */
class AppListAdapter : RecyclerView.Adapter<AppListAdapter.Holder>() {

    private var apps: List<InstalledApp> = emptyList()

    fun submitList(newApps: List<InstalledApp>) {
        apps = newApps
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val body: RelativeLayout = view.findViewById(R.id.appitem_body)
        val icon: ImageView = view.findViewById(R.id.app_icon)
        val name: TextView = view.findViewById(R.id.app_name)
        val packageName: TextView = view.findViewById(R.id.app_package)
        val modeGroup: RadioGroup = view.findViewById(R.id.app_mode)
        val directRadio: RadioButton = view.findViewById(R.id.app_direct_radio)
        val proxyRadio: RadioButton = view.findViewById(R.id.app_proxy_radio)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.installedapp_item, parent, false)
        return Holder(view)
    }

    override fun getItemCount(): Int = apps.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val app = apps.getOrNull(position) ?: return
        // Cached colors: getColor() is a resource lookup and does
        // not belong in the per-bind hot path.
        holder.body.setBackgroundColor(
            if (AppState.isDarkMode) bgColorDark(holder) else bgColorLight(holder)
        )
        holder.name.text = app.appName
        holder.packageName.text = app.packageName
        bindIcon(holder, app)

        holder.modeGroup.setOnCheckedChangeListener(null)
        if (app.mode == 0) {
            holder.directRadio.isChecked = true
        } else {
            holder.proxyRadio.isChecked = true
        }
        holder.modeGroup.setOnCheckedChangeListener { _, _ ->
            val newMode = if (holder.proxyRadio.isChecked) 1 else 0
            app.mode = newMode
            AppState.blockedApps
                .firstOrNull { it.packageName == app.packageName }
                ?.mode = newMode
        }
    }

    override fun onViewRecycled(holder: Holder) {
        holder.modeGroup.setOnCheckedChangeListener(null)
        holder.icon.tag = null
        holder.icon.setImageDrawable(null)
        super.onViewRecycled(holder)
    }

    private fun bindIcon(holder: Holder, app: InstalledApp) {
        val cached = iconCache.get(app.packageName)
        if (cached != null) {
            holder.icon.tag = app.packageName
            holder.icon.setImageDrawable(cached)
            return
        }
        // Fallback first so recycled rows never show the previous app.
        holder.icon.tag = app.packageName
        holder.icon.setImageResource(android.R.drawable.sym_def_app_icon)
        val context = holder.itemView.context.applicationContext
        // One in-flight load per package: fast scrolling rebinds the
        // same rows repeatedly and used to queue duplicate decodes.
        if (!iconInFlight.add(app.packageName)) return
        iconExecutor.execute {
            try {
                val drawable = try {
                    context.packageManager.getApplicationIcon(app.packageName)
                } catch (t: Throwable) {
                    // NameNotFound, dead PackageManager, broken OEM icon
                    // resources: the fallback icon stays.
                    null
                }
                if (drawable != null) {
                    iconCache.put(app.packageName, drawable)
                    holder.icon.post {
                        if (holder.icon.tag == app.packageName) {
                            holder.icon.setImageDrawable(drawable)
                        }
                    }
                }
            } finally {
                iconInFlight.remove(app.packageName)
            }
        }
    }

    private var cachedBgDark: Int? = null
    private var cachedBgLight: Int? = null

    private fun bgColorDark(holder: Holder): Int = cachedBgDark
        ?: ContextCompat.getColor(holder.itemView.context, R.color.ConfBgDark)
            .also { cachedBgDark = it }

    private fun bgColorLight(holder: Holder): Int = cachedBgLight
        ?: ContextCompat.getColor(holder.itemView.context, R.color.ConfBgLight)
            .also { cachedBgLight = it }

    companion object {
        // Byte-bounded (~4 MiB): a count bound of 128 full-size
        // adaptive-icon drawables can hold far more bitmap memory
        // than intended on high-density devices.
        private val iconCache = object : LruCache<String, Drawable>(4 * 1024) {
            override fun sizeOf(key: String, value: Drawable): Int {
                val w = maxOf(1, value.intrinsicWidth)
                val h = maxOf(1, value.intrinsicHeight)
                return maxOf(1, w * h * 4 / 1024)
            }
        }
        private val iconExecutor = Executors.newFixedThreadPool(4)

        /** Drop decoded icons under memory pressure (onTrimMemory). */
        fun clearIconCache() {
            iconCache.evictAll()
        }
        private val iconInFlight: MutableSet<String> =
            java.util.Collections.newSetFromMap(
                java.util.concurrent.ConcurrentHashMap<String, Boolean>()
            )
    }
}
