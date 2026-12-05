package com.hamkar.v2plus.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Matrix
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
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
    initialConfigs: List<ServerConfig>,
    var clickable: Boolean,
    private val context: Context,
) : RecyclerView.Adapter<ConfigAdapter.Holder>() {

    private var configs: List<ServerConfig> = initialConfigs
    private var stableIds: List<Long> = computeStableIds(initialConfigs)

    init {
        // Stable ids let the item animator track rows across a
        // subscription update instead of rebinding the whole list.
        setHasStableIds(true)
    }

    /**
     * Replace the list with DiffUtil so added/removed/changed servers
     * animate in place (and scroll position is kept) instead of a
     * full notifyDataSetChanged() flash. Identity is name+outbounds;
     * ping/proto changes are content changes on the same row.
     */
    private var diffGeneration = 0

    fun updateConfigs(newConfigs: List<ServerConfig>, newClickable: Boolean) {
        val oldConfigs = configs
        // Large lists: DiffUtil on the main thread is a visible
        // freeze during subscription update. Compute on a worker
        // and dispatch on main; a generation guard drops stale
        // results if a newer update lands meanwhile.
        if (oldConfigs.size + newConfigs.size > 400) {
            val generation = ++diffGeneration
            Thread {
                val diff = computeDiff(oldConfigs, newConfigs)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (generation == diffGeneration) {
                        applyDiff(newConfigs, newClickable, diff)
                    }
                }
            }.start()
            return
        }
        diffGeneration++
        applyDiff(newConfigs, newClickable, computeDiff(oldConfigs, newConfigs))
    }

    private fun computeDiff(
        oldConfigs: List<ServerConfig>,
        newConfigs: List<ServerConfig>,
    ): DiffUtil.DiffResult =
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldConfigs.size
            override fun getNewListSize(): Int = newConfigs.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                oldConfigs[oldPos].name == newConfigs[newPos].name &&
                    oldConfigs[oldPos].outbounds == newConfigs[newPos].outbounds

            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                val old = oldConfigs[oldPos]
                val new = newConfigs[newPos]
                return old.pingVal == new.pingVal && old.proto == new.proto
            }

            override fun getChangePayload(oldPos: Int, newPos: Int): Any = PAYLOAD_PING
        })

    private fun applyDiff(
        newConfigs: List<ServerConfig>,
        newClickable: Boolean,
        diff: DiffUtil.DiffResult,
    ) {
        val clickableChanged = clickable != newClickable
        configs = newConfigs
        stableIds = computeStableIds(newConfigs)
        clickable = newClickable
        diff.dispatchUpdatesTo(this)
        if (clickableChanged && configs.isNotEmpty()) {
            notifyItemRangeChanged(0, configs.size, PAYLOAD_STATE)
        }
    }

    override fun getItemId(position: Int): Long =
        stableIds.getOrElse(position) { RecyclerView.NO_ID }

    private fun computeStableIds(list: List<ServerConfig>): List<Long> {
        // Exact duplicate configs would collide; fold an occurrence
        // counter into the hash so every row keeps a unique id.
        val seen = HashMap<Long, Int>()
        return list.map { config ->
            var hash = config.name.hashCode().toLong()
            hash = hash * 31 + config.outbounds.hashCode()
            val occurrence = seen.getOrDefault(hash, 0)
            seen[hash] = occurrence + 1
            hash * 31 + occurrence
        }
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val bodyLayout: LinearLayout = view.findViewById(R.id.config_body)
        val flagView: ImageView = view.findViewById(R.id.config_contry)
        val nameView: TextView = view.findViewById(R.id.config_name)
        val protoView: TextView = view.findViewById(R.id.config_proto)
        val pingView: TextView = view.findViewById(R.id.config_ping)
        val groupView: TextView = view.findViewById(R.id.config_group)
        val brandRow: View = view.findViewById(R.id.config_brand_row)
        val brandIcon: ImageView = view.findViewById(R.id.config_brand_icon)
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
        // Cached per name: resolve() scans the name and, on the
        // fallback path, matches against every country — per bind.
        val resolvedFlag = flagCache.get(config.name)
            ?: FlagResolver.resolve(config.name, AppState.countries)
                .also { flagCache.put(config.name, it) }
        val flagRes = resolvedFlag.country?.resource ?: R.drawable.unknown_country
        if (holder.flagView.tag != flagRes) {
            holder.flagView.tag = flagRes
            holder.flagView.setImageResource(flagRes)
        }
        applyFlagMatrix(holder.flagView)
        holder.nameView.text = resolvedFlag.displayName

        holder.protoView.text = if (config.proto.isNotEmpty()) "· " + config.proto else ""
        bindBrand(holder, config)
        bindPing(holder, config, dark, animate = false)
        bindSelection(holder, position, dark, animate = false)
        bindAccessibility(holder, config, position, dark)
        bindClickable(holder)
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
            return
        }
        val config = configs[position]
        val dark = AppState.isDarkMode
        if (PAYLOAD_PING in payloads) {
            holder.protoView.text = if (config.proto.isNotEmpty()) "· " + config.proto else ""
            bindPing(holder, config, dark, animate = true)
            bindAccessibility(holder, config, position, dark)
        }
        if (PAYLOAD_SELECTION in payloads || PAYLOAD_STATE in payloads) {
            bindSelection(holder, position, dark, animate = PAYLOAD_SELECTION in payloads)
            bindAccessibility(holder, config, position, dark)
            bindClickable(holder)
        }
    }

    // Flag assets are circular-cropped; zoom by sqrt(2) so the circle
    // circumscribes the square frame, then the rounded-corner outline
    // (bg_flag_frame, ~27% radius) clips it into a rounded square.
    private fun applyFlagMatrix(flagView: ImageView) {
        val drawable = flagView.drawable ?: return
        val viewPx = flagView.layoutParams.width
        val intrinsic = drawable.intrinsicWidth
        if (viewPx <= 0 || intrinsic <= 0) return
        val scale = viewPx * 1.4143f / intrinsic
        val offset = (viewPx - intrinsic * scale) / 2f
        flagMatrix.setScale(scale, scale)
        flagMatrix.postTranslate(offset, offset)
        flagView.imageMatrix = flagMatrix
    }

    // Brand/datacenter subtitle under the name (icon + label), cached
    // per config identity; hidden when the provider is unknown.
    private fun bindBrand(holder: Holder, config: ServerConfig) {
        val key = config.name + "\u0000" + config.outbounds.hashCode()
        val brand = if (brandCache.containsKey(key)) brandCache[key]
            else BrandResolver.resolve(config.name, config.outbounds)
                .also { brandCache[key] = it }
        if (brand == null) {
            holder.brandRow.visibility = View.GONE
            holder.groupView.text = ""
            return
        }
        holder.brandRow.visibility = View.VISIBLE
        holder.groupView.text = brand.label
        val iconRes = brandIconRes(brand)
        if (holder.brandIcon.tag != iconRes) {
            holder.brandIcon.tag = iconRes
            holder.brandIcon.setImageResource(iconRes)
        }
    }

    private fun brandIconRes(brand: BrandResolver.Brand): Int = when (brand.iconSlug) {
        "cloudflare" -> R.drawable.ic_brand_cloudflare
        "hetzner" -> R.drawable.ic_brand_hetzner
        "ovh" -> R.drawable.ic_brand_ovh
        "digitalocean" -> R.drawable.ic_brand_digitalocean
        "googlecloud" -> R.drawable.ic_brand_googlecloud
        "vultr" -> R.drawable.ic_brand_vultr
        "akamai" -> R.drawable.ic_brand_akamai
        "contabo" -> R.drawable.ic_brand_contabo
        "scaleway" -> R.drawable.ic_brand_scaleway
        "upcloud" -> R.drawable.ic_brand_upcloud
        "alibabacloud" -> R.drawable.ic_brand_alibabacloud
        "hostinger" -> R.drawable.ic_brand_hostinger
        "gcore" -> R.drawable.ic_brand_gcore
        "fastly" -> R.drawable.ic_brand_fastly
        "netcup" -> R.drawable.ic_brand_netcup
        "ionos" -> R.drawable.ic_brand_ionos
        "godaddy" -> R.drawable.ic_brand_godaddy
        "namecheap" -> R.drawable.ic_brand_namecheap
        "flydotio" -> R.drawable.ic_brand_flydotio
        "vercel" -> R.drawable.ic_brand_vercel
        "datacamp" -> R.drawable.ic_brand_datacamp
        else -> R.drawable.ic_servers // generic Lucide server icon
    }

    private fun bindPing(holder: Holder, config: ServerConfig, dark: Boolean, animate: Boolean) {
        // Three distinct states: measured (>0), not measured yet (0 —
        // e.g. a config that just arrived via subscription update), and
        // probe failed (<0). The original rendered 0 and -1 identically
        // as "ping: -1ms", so every freshly updated list looked broken.
        val (color, text) = when {
            config.pingVal > 0 ->
                (when {
                    dark && holder.bindingAdapterPosition == AppState.selectedPos -> Color.rgb(128, 245, 196)
                    dark -> Color.rgb(10, 207, 131)
                    else -> Color.rgb(0, 108, 68)
                }) to
                    if (config.pingVal > 999) "ping: 999+ms" else "ping: ${config.pingVal}ms"
            config.pingVal < 0 ->
                (when {
                    dark && holder.bindingAdapterPosition == AppState.selectedPos -> Color.rgb(255, 208, 208)
                    dark -> Color.rgb(255, 107, 107)
                    else -> Color.rgb(185, 32, 22)
                }) to
                    "ping: failed"
            else ->
                (when {
                    dark && holder.bindingAdapterPosition == AppState.selectedPos -> Color.rgb(214, 228, 240)
                    dark -> Color.rgb(145, 163, 182)
                    else -> Color.rgb(95, 102, 109)
                }) to
                    "ping: —"
        }
        holder.pingView.setTextColor(color)
        holder.pingView.backgroundTintList = ColorStateList.valueOf(
            Color.argb(20, Color.red(color), Color.green(color), Color.blue(color))
        )
        if (animate) {
            with(Motion) { holder.pingView.setTextAnimated(text) }
        } else {
            holder.pingView.animate().cancel()
            holder.pingView.alpha = 1f
            holder.pingView.text = text
        }
    }

    private fun bindSelection(holder: Holder, position: Int, dark: Boolean, animate: Boolean) {
        // Selection tint goes on the card itself so the 20dp corners and
        // 1dp outline stay correct (the row is the card's only child).
        val card = holder.bodyLayout.parent as? com.google.android.material.card.MaterialCardView
        if (position == AppState.selectedPos) {
            card?.setCardBackgroundColor(
                cachedColor(if (dark) R.color.selectedConfBgDark else R.color.selectedConfBgLight)
            )
            card?.strokeColor = cachedColor(R.color.selectedConfStroke)
            card?.strokeWidth = (2 * context.resources.displayMetrics.density).toInt()
        } else {
            card?.setCardBackgroundColor(
                cachedColor(if (dark) R.color.ConfBgDark else R.color.ConfBgLight)
            )
            card?.strokeColor = cachedColor(if (dark) R.color.cardStrokeDark else R.color.cardStrokeLight)
            card?.strokeWidth = (1 * context.resources.displayMetrics.density).toInt()
        }
        if (animate) {
            with(Motion) { holder.itemView.pulse() }
        } else {
            holder.itemView.scaleX = 1f
            holder.itemView.scaleY = 1f
        }
    }

    // TalkBack: one clear label per row (name, protocol, ping, selected
    // state) instead of fragmented child announcements; secondary text
    // colors are raised on the selected tint where the palette's
    // onSurfaceVariant falls below WCAG AA (light 4.02:1, dark 2.51:1).
    private fun bindAccessibility(holder: Holder, config: ServerConfig, position: Int, dark: Boolean) {
        val selected = position == AppState.selectedPos
        holder.bodyLayout.isSelected = selected
        val ping = when {
            config.pingVal > 0 -> "ping ${config.pingVal} milliseconds"
            config.pingVal < 0 -> "ping failed"
            else -> "ping not measured"
        }
        holder.bodyLayout.contentDescription = buildString {
            append(holder.nameView.text)
            if (holder.groupView.text.isNotEmpty()) append(", ").append(holder.groupView.text)
            if (config.proto.isNotEmpty()) append(", ").append(config.proto)
            append(", ").append(ping)
            if (selected) append(", selected")
        }
        val secondary = when {
            selected && dark -> Color.rgb(199, 214, 228) // 5.49:1 on #2B5278
            selected -> Color.rgb(84, 98, 110) // 5.41:1 on #E3F0FA
            dark -> Color.rgb(127, 145, 164) // 5.03:1 on #17212B
            else -> Color.rgb(112, 117, 121) // 4.66:1 on #FFFFFF
        }
        holder.protoView.setTextColor(secondary)
        holder.groupView.setTextColor(secondary)
        holder.brandIcon.imageTintList = ColorStateList.valueOf(secondary)
    }

    private fun bindClickable(holder: Holder) {
        if (clickable) {
            holder.itemView.alpha = 1.0f
            holder.bodyLayout.setOnClickListener {
                val position = holder.bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return@setOnClickListener
                val previous = AppState.selectedPos
                AppState.selectedConfig = configs[position]
                AppState.selectedPos = position
                SettingsStore.selectedPos = position
                if (previous in configs.indices && previous != position) {
                    notifyItemChanged(previous, PAYLOAD_SELECTION)
                }
                notifyItemChanged(position, PAYLOAD_SELECTION)
            }
        } else {
            holder.itemView.alpha = 0.8f
            holder.bodyLayout.setOnClickListener(null)
        }
    }

    override fun onViewRecycled(holder: Holder) {
        // A recycled row must never arrive mid-animation.
        holder.itemView.animate().cancel()
        holder.itemView.alpha = 1f
        holder.itemView.scaleX = 1f
        holder.itemView.scaleY = 1f
        holder.pingView.animate().cancel()
        holder.pingView.alpha = 1f
        super.onViewRecycled(holder)
    }

    // Cached selection colors (getColor per bind is a resource
    // lookup in the scroll hot path) and a reusable flag matrix.
    private val colorCache = HashMap<Int, Int>()
    private fun cachedColor(res: Int): Int =
        colorCache.getOrPut(res) { ContextCompat.getColor(context, res) }
    private val flagMatrix = Matrix()

    companion object {
        private val flagCache =
            android.util.LruCache<String, FlagResolver.Result>(256)
        private val brandCache = HashMap<String, BrandResolver.Brand?>()
        const val PAYLOAD_PING = "payload_ping"
        const val PAYLOAD_SELECTION = "payload_selection"
        const val PAYLOAD_STATE = "payload_state"
    }
}
