package com.hamkar.v2plus.ui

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

/**
 * Per-app tunneling list adapter (the original u4.c). Toggling a radio
 * writes the mode into both the live [InstalledApp] list and its serialized
 * mirror in AppState; PerAppTunnelingActivity persists the mirror.
 */
class AppListAdapter(
    private val apps: List<InstalledApp>,
) : RecyclerView.Adapter<AppListAdapter.Holder>() {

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
        val app = apps[position]
        holder.body.setBackgroundColor(
            ContextCompat.getColor(
                holder.itemView.context,
                if (AppState.isDarkMode) R.color.ConfBgDark else R.color.ConfBgLight,
            )
        )
        holder.name.text = app.appName
        holder.packageName.text = app.packageName
        @Suppress("DEPRECATION")
        holder.icon.setBackgroundDrawable(app.icon)

        holder.modeGroup.setOnCheckedChangeListener(null)
        if (app.mode == 0) {
            holder.directRadio.isChecked = true
        } else {
            holder.proxyRadio.isChecked = true
        }
        holder.modeGroup.tag = position
        holder.modeGroup.setOnCheckedChangeListener { group, _ ->
            val pos = group.tag as? Int ?: return@setOnCheckedChangeListener
            val newMode = if (holder.proxyRadio.isChecked) 1 else 0
            apps[pos].mode = newMode
            AppState.blockedApps.getOrNull(pos)?.mode = newMode
        }
    }
}
