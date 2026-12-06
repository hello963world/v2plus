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
import com.hamkar.v2plus.data.RecentLocations
import com.hamkar.v2plus.data.SettingsStore
import com.hamkar.v2plus.types.ServerConfig

/**
 * Server list adapter. Two presentations:
 *
 * - Flat (default): one row per config, position == config index.
 * - VPN Locations ([setLocationsPresentation]): ExpressVPN-style
 *   sections — Fastest Servers, Recent Locations, country groups
 *   with expand/collapse, search filtering, Recommended/All tabs.
 *   A server may appear in several sections; every row carries its
 *   config index so selection/ping stay mapped to AppState.configs.
 *
 * [clickable] mirrors the original flag (the host sets it false
 * while a connection is up/being made or a ping run is active).
 * It no longer gates selection and no longer dims rows: Locations
 * is where users switch servers, and the normal switching state
 * is "connected" — swallowing those taps (and rendering the rows
 * dimmed, i.e. disabled-looking) made the list look dead on
 * device (beta.3 report). Selection is plain persisted state;
 * the in-flight connect, if any, already snapshotted its target.
 */
class ConfigAdapter(
    initialConfigs: List<ServerConfig>,
    var clickable: Boolean,
    private val context: Context,
) : RecyclerView.Adapter<ConfigAdapter.Holder>() {

    private var configs: List<ServerConfig> = initialConfigs

    /** Fired after a row tap actually changes the selection. */
    var onSelectionChanged: (() -> Unit)? = null

    // Locations presentation state (flat until enabled).
    private var locationsMode = false
    private var tab = LocationsLogic.Tab.RECOMMENDED
    private var query = ""
    private var recentKeys: List<String> = emptyList()
    private val expandedCountries = mutableSetOf<String>()
    private val collapsedCountries = mutableSetOf<String>()

    private var rows: List<LocationsLogic.Row> = flatRows(initialConfigs)
    private var stableIds: List<Long> = computeStableIds(rows)

    init {
        // Stable ids let the item animator track rows across a
        // subscription update instead of rebinding the whole list.
        setHasStableIds(true)
    }

    private fun flatRows(list: List<ServerConfig>): List<LocationsLogic.Row> =
        list.indices.map { LocationsLogic.Row.Server(it, SECTION_FLAT) }

    /** Enable/refresh the VPN Locations presentation. */
    fun setLocationsPresentation(
        newTab: LocationsLogic.Tab,
        newQuery: String,
        newRecentKeys: List<String>,
    ) {
        locationsMode = true
        tab = newTab
        query = newQuery
        recentKeys = newRecentKeys
        refreshRows(configs, clickable)
    }

    /**
     * Replace the config list with DiffUtil so added/removed/changed
     * servers animate in place (scroll kept) instead of a full
     * notifyDataSetChanged() flash.
     */
    private var diffGeneration = 0

    fun updateConfigs(newConfigs: List<ServerConfig>, newClickable: Boolean) {
        refreshRows(newConfigs, newClickable)
    }

    /** Update configs and locations presentation in one diff. */
    fun refreshLocations(
        newConfigs: List<ServerConfig>,
        newClickable: Boolean,
        newTab: LocationsLogic.Tab,
        newQuery: String,
        newRecentKeys: List<String>,
    ) {
        locationsMode = true
        tab = newTab
        query = newQuery
        recentKeys = newRecentKeys
        refreshRows(newConfigs, newClickable)
    }

    private fun refreshRows(newConfigs: List<ServerConfig>, newClickable: Boolean) {
        val oldRows = rows
        val oldConfigs = configs
        val newRows = buildRows(newConfigs)
        // Large lists: DiffUtil on the main thread is a visible
        // freeze during subscription update. Compute on a worker
        // and dispatch on main; a generation guard drops stale
        // results if a newer update lands meanwhile.
        if (oldRows.size + newRows.size > 400) {
            val generation = ++diffGeneration
            Thread {
                val diff = computeDiff(oldRows, oldConfigs, newRows, newConfigs)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (generation == diffGeneration) {
                        applyDiff(newConfigs, newClickable, newRows, diff)
                    }
                }
            }.start()
            return
        }
        diffGeneration++
        applyDiff(
            newConfigs, newClickable, newRows,
            computeDiff(oldRows, oldConfigs, newRows, newConfigs),
        )
    }

    private fun buildRows(list: List<ServerConfig>): List<LocationsLogic.Row> {
        if (!locationsMode) return flatRows(list)
        val entries = list.mapIndexed { index, config ->
            val country = resolvedFlag(config).country
            val brand = brandFor(config)
            LocationsLogic.Entry(
                index = index,
                config = config,
                countryName = country?.name,
                searchText = buildString {
                    append(config.name).append(' ')
                    append(country?.name.orEmpty()).append(' ')
                    append(brand?.label.orEmpty()).append(' ')
                    append(config.proto)
                },
            )
        }
        return LocationsLogic.buildRows(
            entries = entries,
            tab = tab,
            query = query,
            recentKeys = recentKeys,
            keyFor = { RecentLocations.keyFor(it) },
            expandedCountries = expandedCountries,
            collapsedCountries = collapsedCountries,
        )
    }

    private fun computeDiff(
        oldRows: List<LocationsLogic.Row>,
        oldConfigs: List<ServerConfig>,
        newRows: List<LocationsLogic.Row>,
        newConfigs: List<ServerConfig>,
    ): DiffUtil.DiffResult =
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldRows.size
            override fun getNewListSize(): Int = newRows.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                oldRows[oldPos].key == newRows[newPos].key

            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                val old = oldRows[oldPos]
                val new = newRows[newPos]
                return when {
                    old is LocationsLogic.Row.Server && new is LocationsLogic.Row.Server -> {
                        val o = oldConfigs.getOrNull(old.index)
                        val n = newConfigs.getOrNull(new.index)
                        o?.name == n?.name && o?.outbounds == n?.outbounds &&
                            o?.pingVal == n?.pingVal && o?.proto == n?.proto
                    }
                    old is LocationsLogic.Row.CountryHeader &&
                        new is LocationsLogic.Row.CountryHeader ->
                        old.count == new.count && old.expanded == new.expanded
                    else -> old == new
                }
            }

            override fun getChangePayload(oldPos: Int, newPos: Int): Any = PAYLOAD_PING
        })

    private fun applyDiff(
        newConfigs: List<ServerConfig>,
        newClickable: Boolean,
        newRows: List<LocationsLogic.Row>,
        diff: DiffUtil.DiffResult,
    ) {
        val clickableChanged = clickable != newClickable
        configs = newConfigs
        rows = newRows
        stableIds = computeStableIds(newRows)
        clickable = newClickable
        diff.dispatchUpdatesTo(this)
        if (clickableChanged && rows.isNotEmpty()) {
            notifyItemRangeChanged(0, rows.size, PAYLOAD_STATE)
        }
    }

    override fun getItemId(position: Int): Long =
        stableIds.getOrElse(position) { RecyclerView.NO_ID }

    private fun computeStableIds(list: List<LocationsLogic.Row>): List<Long> {
        val seen = HashMap<Long, Int>()
        return list.map { row ->
            val hash = row.key.hashCode().toLong()
            val occurrence = seen.getOrDefault(hash, 0)
            seen[hash] = occurrence + 1
            hash * 31 + occurrence
        }
    }

    /** Notify every visible row showing config [index] (ping/selection). */
    fun notifyConfigIndex(index: Int, payload: Any = PAYLOAD_PING) {
        rows.forEachIndexed { position, row ->
            if (row is LocationsLogic.Row.Server && row.index == index) {
                notifyItemChanged(position, payload)
            }
        }
    }

    open class Holder(view: View) : RecyclerView.ViewHolder(view)

    class ServerHolder(view: View) : Holder(view) {
        /**
         * Config index captured at bind time. Click resolution
         * prefers the live adapter position, but a holder can
         * legitimately report NO_POSITION while it is still bound
         * and visible (mid-animation, or a holder driven outside a
         * laid-out RecyclerView); without this fallback such taps
         * were silently dropped — server rows looked dead and a
         * search result could not be selected.
         */
        var boundConfigIndex: Int = -1
        val bodyLayout: LinearLayout = view.findViewById(R.id.config_body)
        val flagView: ImageView = view.findViewById(R.id.config_contry)
        val nameView: TextView = view.findViewById(R.id.config_name)
        val protoView: TextView = view.findViewById(R.id.config_proto)
        val pingView: TextView = view.findViewById(R.id.config_ping)
        val qualityView: TextView = view.findViewById(R.id.config_quality)
        val signalView: ImageView = view.findViewById(R.id.config_signal)
        val groupView: TextView = view.findViewById(R.id.config_group)
        val brandRow: View = view.findViewById(R.id.config_brand_row)
        val brandIcon: ImageView = view.findViewById(R.id.config_brand_icon)
    }

    class HeaderHolder(view: View) : Holder(view) {
        val iconView: ImageView = view.findViewById(R.id.location_header_icon)
        val titleView: TextView = view.findViewById(R.id.location_header_title)
        val trailingView: TextView = view.findViewById(R.id.location_header_trailing)
        val chevronView: ImageView = view.findViewById(R.id.location_header_chevron)
    }

    class CountryHolder(view: View) : Holder(view) {
        /** Country captured at bind time; see [ServerHolder.boundConfigIndex]. */
        var boundCountry: String? = null
        val bodyLayout: View = view.findViewById(R.id.location_country_body)
        val flagView: ImageView = view.findViewById(R.id.location_country_flag)
        val nameView: TextView = view.findViewById(R.id.location_country_name)
        val countView: TextView = view.findViewById(R.id.location_country_count)
        val chevronView: ImageView = view.findViewById(R.id.location_country_chevron)
    }

    class EmptyHolder(view: View) : Holder(view) {
        val textView: TextView = view.findViewById(R.id.location_empty_text)
    }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is LocationsLogic.Row.Server -> VIEW_SERVER
        is LocationsLogic.Row.Header -> VIEW_HEADER
        is LocationsLogic.Row.CountryHeader -> VIEW_COUNTRY
        is LocationsLogic.Row.Empty -> VIEW_EMPTY
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_HEADER -> HeaderHolder(
                inflater.inflate(R.layout.item_location_header, parent, false),
            )
            VIEW_COUNTRY -> CountryHolder(
                inflater.inflate(R.layout.item_location_country, parent, false),
            ).also { holder ->
                // One listener per holder, installed once; reads
                // current row state at click time.
                holder.bodyLayout.setOnClickListener {
                    val row = rows.getOrNull(holder.bindingAdapterPosition)
                        as? LocationsLogic.Row.CountryHeader
                    val country = row?.country ?: holder.boundCountry
                        ?: return@setOnClickListener
                    toggleCountry(country)
                }
            }
            VIEW_EMPTY -> EmptyHolder(
                inflater.inflate(R.layout.item_location_empty, parent, false),
            )
            else -> {
                val layout = if (AppState.isDarkMode) {
                    R.layout.server_item_dark
                } else {
                    R.layout.server_item_light
                }
                ServerHolder(inflater.inflate(layout, parent, false)).also { holder ->
                    holder.bodyLayout.setOnClickListener {
                        // Never gated on [clickable]: see the class
                        // doc. A tap here is a selection, in every
                        // connection state.
                        val row = rows.getOrNull(holder.bindingAdapterPosition)
                            as? LocationsLogic.Row.Server
                        val index = row?.index ?: holder.boundConfigIndex
                        if (index < 0) return@setOnClickListener
                        selectConfig(index)
                    }
                }
            }
        }
    }

    private fun selectConfig(index: Int) {
        if (index !in configs.indices) return
        val previous = AppState.selectedPos
        AppState.selectedConfig = configs[index]
        AppState.selectedPos = index
        SettingsStore.selectedPos = index
        if (previous != index) {
            notifyConfigIndex(previous, PAYLOAD_SELECTION)
            // The Home Selected/map cards bind only in
            // MainActivity.refreshHome(); without this the card
            // kept showing the old server after a Locations tap
            // until some unrelated event refreshed it.
            onSelectionChanged?.invoke()
        }
        notifyConfigIndex(index, PAYLOAD_SELECTION)
    }

    private fun toggleCountry(country: String) {
        // Recommended groups start collapsed, All groups expanded;
        // toggling flips whichever set governs the current tab.
        if (tab == LocationsLogic.Tab.ALL) {
            if (!collapsedCountries.remove(country)) collapsedCountries.add(country)
        } else {
            if (!expandedCountries.remove(country)) expandedCountries.add(country)
        }
        refreshRows(configs, clickable)
    }

    override fun getItemCount(): Int = rows.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        when (val row = rows[position]) {
            is LocationsLogic.Row.Server ->
                bindServer(holder as ServerHolder, row.index, row.section)
            is LocationsLogic.Row.Header -> {
                val header = holder as HeaderHolder
                header.titleView.text = row.title
                header.iconView.setImageResource(
                    when {
                        row.title.startsWith("Fastest") -> R.drawable.ic_zap
                        row.title.startsWith("Recent") -> R.drawable.ic_history
                        row.title.startsWith("Most Popular") -> R.drawable.ic_thumbs_up
                        row.title.startsWith("Search") -> R.drawable.ic_search
                        else -> R.drawable.ic_globe
                    },
                )
                header.trailingView.text = row.trailing.orEmpty()
                val trailingVisibility =
                    if (row.trailing.isNullOrEmpty()) View.GONE else View.VISIBLE
                header.trailingView.visibility = trailingVisibility
                header.chevronView.visibility = trailingVisibility
            }
            is LocationsLogic.Row.CountryHeader -> bindCountry(holder as CountryHolder, row)
            is LocationsLogic.Row.Empty ->
                (holder as EmptyHolder).textView.text = row.message
        }
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty() || holder !is ServerHolder) {
            onBindViewHolder(holder, position)
            return
        }
        val row = rows.getOrNull(position) as? LocationsLogic.Row.Server ?: return
        val config = configs.getOrNull(row.index) ?: return
        val dark = AppState.isDarkMode
        if (PAYLOAD_PING in payloads) {
            holder.protoView.text = if (config.proto.isNotEmpty()) "· " + config.proto else ""
            bindPing(holder, config, row.index, dark, animate = true, section = row.section)
            bindAccessibility(holder, config, row.index, dark)
        }
        if (PAYLOAD_SELECTION in payloads || PAYLOAD_STATE in payloads) {
            bindSelection(holder, row.index, dark, animate = PAYLOAD_SELECTION in payloads)
            bindAccessibility(holder, config, row.index, dark)
            bindClickable(holder)
        }
    }

    private fun bindServer(holder: ServerHolder, configIndex: Int, section: String) {
        holder.boundConfigIndex = configIndex
        val config = configs[configIndex]
        val dark = AppState.isDarkMode

        // Name + flag: a complete flag emoji is two regional-indicator
        // code points (four UTF-16 chars), not one surrogate pair.
        // FlagResolver also handles flags after prefixes/whitespace and
        // falls back to a country name/code in the server name.
        val resolvedFlag = resolvedFlag(config)
        val flagRes = resolvedFlag.country?.resource ?: R.drawable.unknown_country
        if (holder.flagView.tag != flagRes) {
            holder.flagView.tag = flagRes
            holder.flagView.setImageResource(flagRes)
            // Matrix depends only on flag + fixed view size; setting
            // it on every bind invalidates the ImageView each time.
            applyFlagMatrix(holder.flagView)
        }
        holder.nameView.text = resolvedFlag.displayName

        holder.protoView.text = if (config.proto.isNotEmpty()) "· " + config.proto else ""
        bindBrand(holder, config)
        bindPing(holder, config, configIndex, dark, animate = false, section = section)
        bindSelection(holder, configIndex, dark, animate = false)
        bindAccessibility(holder, config, configIndex, dark)
        bindClickable(holder)
    }

    private fun bindCountry(holder: CountryHolder, row: LocationsLogic.Row.CountryHeader) {
        holder.boundCountry = row.country
        val flagConfig = configs.getOrNull(row.flagIndex)
        val flagRes = flagConfig?.let { resolvedFlag(it).country?.resource }
            ?: R.drawable.unknown_country
        if (holder.flagView.tag != flagRes) {
            holder.flagView.tag = flagRes
            holder.flagView.setImageResource(flagRes)
            applyFlagMatrix(holder.flagView)
        }
        holder.nameView.text = row.country
        holder.countView.text =
            if (row.count == 1) "1 location" else "${row.count} locations"
        // Chevron points down when expanded. RTL mirroring is handled
        // by the drawable itself (autoMirrored on ic_chevron_right,
        // audit F6) — a manual scaleX flip here would double-mirror it.
        holder.chevronView.rotation = if (row.expanded) 90f else 0f
        holder.bodyLayout.contentDescription =
            "${row.country}, ${holder.countView.text}, " +
                if (row.expanded) "expanded" else "collapsed"
        // Country rows were never click-gated; don't dim them
        // either (see bindClickable).
        holder.itemView.alpha = 1.0f
    }

    private fun resolvedFlag(config: ServerConfig): FlagResolver.Result =
        flagCache.get(config.name)
            ?: FlagResolver.resolve(config.name, AppState.countries)
                .also { flagCache.put(config.name, it) }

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
    // per config identity; bindBrand falls back to the endpoint host
    // when the provider is unknown, hidden only when neither exists.
    private fun brandFor(config: ServerConfig): BrandResolver.Brand? {
        // Int key: string concat + hashing the outbound text on
        // every bind is scroll-path waste.
        val key = config.name.hashCode() * 31 + config.outbounds.hashCode()
        return if (brandCache.containsKey(key)) brandCache[key]
            else BrandResolver.resolve(config.name, config.outbounds)
                .also { brandCache[key] = it }
    }

    private fun bindBrand(holder: ServerHolder, config: ServerConfig) {
        val brand = brandFor(config)
        if (brand != null) {
            holder.brandRow.visibility = View.VISIBLE
            holder.groupView.text = brand.label
            val iconRes = brandIconRes(brand)
            if (holder.brandIcon.tag != iconRes) {
                holder.brandIcon.tag = iconRes
                holder.brandIcon.setImageResource(iconRes)
            }
            return
        }
        // No provider is identifiable for this entry — the
        // subscription payload carries no provider/logo field at
        // all (see BrandResolver's doc), and neither the name nor
        // the endpoint host exposes one. Fall back to the
        // datacenter endpoint itself with the generic server
        // icon, so the row still identifies its datacenter
        // instead of silently showing nothing (the beta.3
        // "datacenter logos are not displayed" report: with
        // panel-style names every row resolved to null and the
        // whole subtitle stayed gone).
        val host = BrandResolver.endpointHost(config.outbounds)
        if (host == null) {
            holder.brandRow.visibility = View.GONE
            holder.groupView.text = ""
            return
        }
        holder.brandRow.visibility = View.VISIBLE
        holder.groupView.text = host
        val iconRes = R.drawable.ic_servers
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

    // Semantic color tokens (colors.xml), cached per resource id.
    private val tokenCache = HashMap<Int, Int>()
    private fun token(id: Int): Int =
        tokenCache.getOrPut(id) { ContextCompat.getColor(context, id) }

    private fun bindPing(
        holder: ServerHolder,
        config: ServerConfig,
        configIndex: Int,
        dark: Boolean,
        animate: Boolean,
        section: String = SECTION_FLAT,
    ) {
        // ExpressVPN locations grammar (spec D16): the quality label
        // and signal bars appear only in the Fastest Servers section;
        // every other section shows a plain grey ms value on the ping
        // line and no quality row.
        val showQuality = section == LocationsLogic.SECTION_FASTEST
        holder.qualityView.visibility = if (showQuality) View.VISIBLE else View.GONE
        holder.signalView.visibility = if (showQuality) View.VISIBLE else View.GONE
        if (!showQuality) {
            val grey = when {
                dark && configIndex == AppState.selectedPos ->
                    token(R.color.row_secondary_selected_dark)
                dark -> token(R.color.row_secondary_dark)
                configIndex == AppState.selectedPos ->
                    token(R.color.row_secondary_selected_light)
                else -> token(R.color.row_secondary_light)
            }
            holder.pingView.setTextColor(grey)
            if (holder.pingView.tag != 0) {
                holder.pingView.tag = 0
                holder.pingView.backgroundTintList = tintList(android.graphics.Color.TRANSPARENT)
            }
            val greyText = when {
                config.pingVal > 0 ->
                    if (config.pingVal > 999) "999+ ms" else "${config.pingVal} ms"
                config.pingVal < 0 -> "failed"
                else -> "—"
            }
            if (animate) {
                with(Motion) { holder.pingView.setTextAnimated(greyText) }
            } else {
                holder.pingView.animate().cancel()
                holder.pingView.alpha = 1f
                holder.pingView.text = greyText
            }
            return
        }
        // Three distinct states: measured (>0), not measured yet (0 —
        // e.g. a config that just arrived via subscription update), and
        // probe failed (<0). The original rendered 0 and -1 identically
        // as "ping: -1ms", so every freshly updated list looked broken.
        val selected = configIndex == AppState.selectedPos
        val (color, text) = when {
            config.pingVal > 0 ->
                (when {
                    dark && selected -> token(R.color.ping_good_selected_dark)
                    dark -> token(R.color.ping_good_dark)
                    else -> token(R.color.ping_good_light)
                }) to
                    if (config.pingVal > 999) "ping: 999+ms" else "ping: ${config.pingVal}ms"
            config.pingVal < 0 ->
                (when {
                    dark && selected -> token(R.color.ping_bad_selected_dark)
                    dark -> token(R.color.ping_bad_dark)
                    else -> token(R.color.ping_bad_light)
                }) to
                    "ping: failed"
            else ->
                (when {
                    dark && selected -> token(R.color.ping_neutral_selected_dark)
                    dark -> token(R.color.ping_neutral_dark)
                    else -> token(R.color.ping_neutral_light)
                }) to
                    "ping: —"
        }
        holder.pingView.setTextColor(color)
        val tint = Color.argb(20, Color.red(color), Color.green(color), Color.blue(color))
        if (holder.pingView.tag != tint) {
            holder.pingView.tag = tint
            holder.pingView.backgroundTintList = tintList(tint)
        }
        // Quality label + signal bars (Excellent/Good/Fair/…).
        val quality = LocationsLogic.qualityFor(config.pingVal)
        holder.qualityView.text = quality.label
        holder.qualityView.setTextColor(color)
        val signalRes = when (quality.bars) {
            4 -> R.drawable.ic_signal_4
            3 -> R.drawable.ic_signal_3
            2 -> R.drawable.ic_signal_2
            1 -> R.drawable.ic_signal_1
            else -> R.drawable.ic_signal_0
        }
        if (holder.signalView.tag != signalRes) {
            holder.signalView.tag = signalRes
            holder.signalView.setImageResource(signalRes)
        }
        if (holder.signalView.imageTintList?.defaultColor != color) {
            holder.signalView.imageTintList = tintList(color)
        }
        if (animate) {
            with(Motion) { holder.pingView.setTextAnimated(text) }
        } else {
            holder.pingView.animate().cancel()
            holder.pingView.alpha = 1f
            holder.pingView.text = text
        }
    }

    private fun bindSelection(holder: ServerHolder, configIndex: Int, dark: Boolean, animate: Boolean) {
        // Flat tint on the whole row, no outline stroke (the divider
        // stays inset under the text); no selection checkmark.
        val card = holder.itemView as? com.google.android.material.card.MaterialCardView
        if (configIndex == AppState.selectedPos) {
            card?.setCardBackgroundColor(
                cachedColor(if (dark) R.color.selectedConfBgDark else R.color.selectedConfBgLight)
            )
            card?.strokeWidth = 0
        } else {
            card?.setCardBackgroundColor(
                cachedColor(if (dark) R.color.ConfBgDark else R.color.ConfBgLight)
            )
            card?.strokeWidth = 0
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
    // onSurfaceVariant falls below WCAG AA.
    private fun bindAccessibility(
        holder: ServerHolder,
        config: ServerConfig,
        configIndex: Int,
        dark: Boolean,
    ) {
        val selected = configIndex == AppState.selectedPos
        holder.bodyLayout.isSelected = selected
        val ping = when {
            config.pingVal > 0 -> "ping ${config.pingVal} milliseconds"
            config.pingVal < 0 -> "ping failed"
            else -> "ping not measured"
        }
        val description = buildString {
            append(holder.nameView.text)
            if (holder.groupView.text.isNotEmpty()) append(", ").append(holder.groupView.text)
            if (config.proto.isNotEmpty()) append(", ").append(config.proto)
            append(", ").append(ping)
            val quality = holder.qualityView.text
            if (quality.isNotEmpty()) append(", connection quality ").append(quality)
            if (selected) append(", selected")
        }
        if (holder.bodyLayout.contentDescription != description) {
            holder.bodyLayout.contentDescription = description
        }
        val secondary = when {
            selected && dark -> token(R.color.row_secondary_selected_dark)
            selected -> token(R.color.row_secondary_selected_light)
            dark -> token(R.color.row_secondary_dark)
            else -> token(R.color.row_secondary_light)
        }
        holder.protoView.setTextColor(secondary)
        holder.groupView.setTextColor(secondary)
        if (holder.brandIcon.imageTintList?.defaultColor != secondary) {
            holder.brandIcon.imageTintList = tintList(secondary)
        }
    }

    private fun bindClickable(holder: ServerHolder) {
        // Rows are always interactive now (selection is never
        // gated), so they are never dimmed either — a dimmed row
        // reads as disabled, which is half of why Locations taps
        // looked dead on device. [clickable] survives only as the
        // host's state flag for PAYLOAD_STATE notifications.
        holder.itemView.alpha = 1.0f
    }

    override fun onViewRecycled(holder: Holder) {
        // A recycled row must never arrive mid-animation.
        holder.itemView.animate().cancel()
        holder.itemView.alpha = 1f
        holder.itemView.scaleX = 1f
        holder.itemView.scaleY = 1f
        if (holder is ServerHolder) {
            holder.pingView.animate().cancel()
            holder.pingView.alpha = 1f
            // Drop the bind-time identity: a recycled holder must
            // not act on a stale row if clicked before its next bind.
            holder.boundConfigIndex = -1
        }
        if (holder is CountryHolder) {
            holder.boundCountry = null
        }
        super.onViewRecycled(holder)
    }

    // Cached selection colors (getColor per bind is a resource
    // lookup in the scroll hot path) and a reusable flag matrix.
    private val colorCache = HashMap<Int, Int>()
    private fun cachedColor(res: Int): Int =
        colorCache.getOrPut(res) { ContextCompat.getColor(context, res) }

    // ColorStateList.valueOf allocates per call; the palette here
    // is a handful of colours, so cache by colour value.
    private val tintCache = HashMap<Int, ColorStateList>()
    private fun tintList(color: Int): ColorStateList =
        tintCache.getOrPut(color) { ColorStateList.valueOf(color) }
    private val flagMatrix = Matrix()

    companion object {
        private val flagCache =
            android.util.LruCache<String, FlagResolver.Result>(256)
        private val brandCache = HashMap<Int, BrandResolver.Brand?>()
        private const val SECTION_FLAT = "flat"
        // View type 0 stays the server row (QA binds it directly).
        const val VIEW_SERVER = 0
        const val VIEW_HEADER = 1
        const val VIEW_COUNTRY = 2
        const val VIEW_EMPTY = 3
        const val PAYLOAD_PING = "payload_ping"
        const val PAYLOAD_SELECTION = "payload_selection"
        const val PAYLOAD_STATE = "payload_state"
    }
}
