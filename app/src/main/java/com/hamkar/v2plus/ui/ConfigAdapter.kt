package com.hamkar.v2plus.ui

import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.data.SettingsStore
import com.hamkar.v2plus.types.ServerConfig

/**
 * Server list adapter (the original u4.f). [clickable] mirrors the original's
 * flag: when false the rows render dimmed and ignore clicks (used while a
 * connection is up or being established).
 */
class ConfigAdapter(
    private val configs: List<ServerConfig>,
    var clickable: Boolean,
    private val context: Context,
) : RecyclerView.Adapter<ConfigAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val bodyLayout: LinearLayout = view.findViewById(R.id.config_body)
        val radioStripe: LinearLayout = view.findViewById(R.id.config_radio)
        val flagView: ImageView = view.findViewById(R.id.config_contry)
        val nameView: TextView = view.findViewById(R.id.config_name)
        val protoView: TextView = view.findViewById(R.id.config_proto)
        val pingView: TextView = view.findViewById(R.id.config_ping)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val layout = if (AppState.isDarkMode) R.layout.server_item_dark else R.layout.server_item_light
        val view = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        return Holder(view)
    }

    override fun getItemCount(): Int = configs.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val config = configs[position]
        val dark = AppState.isDarkMode

        // Name + flag: a complete flag emoji is two regional-indicator
        // code points (four UTF-16 chars), not one surrogate pair.
        // FlagResolver also handles flags after prefixes/whitespace and
        // falls back to a country name/code in the server name.
        val resolvedFlag = FlagResolver.resolve(config.name, AppState.countries)
        holder.flagView.setImageResource(
            resolvedFlag.country?.resource ?: R.drawable.unknown_country
        )
        holder.nameView.text = resolvedFlag.displayName

        holder.protoView.text = if (config.proto.isNotEmpty()) "🔐 " + config.proto else ""

        // Three distinct states: measured (>0), not measured yet (0 —
        // e.g. a config that just arrived via subscription update), and
        // probe failed (<0). The original rendered 0 and -1 identically
        // as "ping: -1ms", so every freshly updated list looked broken.
        when {
            config.pingVal > 0 -> {
                holder.pingView.setTextColor(if (dark) Color.rgb(0, 255, 0) else Color.rgb(0, 170, 0))
                holder.pingView.text = "ping: ${config.pingVal}ms"
            }
            config.pingVal < 0 -> {
                holder.pingView.setTextColor(if (dark) Color.rgb(255, 0, 0) else Color.rgb(170, 0, 0))
                holder.pingView.text = "ping: failed"
            }
            else -> {
                holder.pingView.setTextColor(if (dark) Color.rgb(160, 160, 160) else Color.rgb(120, 120, 120))
                holder.pingView.text = "ping: —"
            }
        }

        val card = holder.bodyLayout.parent as? RelativeLayout
        if (position == AppState.selectedPos) {
            card?.setBackgroundColor(
                ContextCompat.getColor(
                    context, if (dark) R.color.selectedConfBgDark else R.color.selectedConfBgLight
                )
            )
            holder.radioStripe.setBackgroundColor(ContextCompat.getColor(context, R.color.selectedConfRadio))
        } else {
            card?.setBackgroundColor(
                ContextCompat.getColor(context, if (dark) R.color.ConfBgDark else R.color.ConfBgLight)
            )
            holder.radioStripe.setBackgroundColor(Color.WHITE)
        }

        if (clickable) {
            holder.itemView.alpha = 1.0f
            holder.bodyLayout.setOnClickListener {
                AppState.selectedConfig = config
                AppState.selectedPos = position
                SettingsStore.selectedPos = position
                notifyDataSetChanged()
            }
        } else {
            holder.itemView.alpha = 0.8f
            holder.bodyLayout.setOnClickListener(null)
        }
    }
}
