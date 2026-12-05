package com.hamkar.v2plus.ui

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Pure parsing/formatting for the bja/bla/gsh subscription payloads.
 *
 * Kept free of Android and Go-bridge types so every server shape can be
 * unit-tested with fixture JSON. The server contract itself is unchanged:
 * bja returns the `configs` array (or the whole body as a bare-array
 * fallback), bla returns expire/size display strings, gsh returns a hash
 * or the "err"/"end" sentinels.
 *
 * The previous implementation parsed bja output through the Gson models
 * CountryConf/OutboundEntry, whose field types (id: Long,
 * outbound: JsonArray) made the whole update fail if the server sent an
 * id as a string or an outbound as a JSON object, and let JSON nulls
 * leak into Kotlin non-null fields (name/outbounds) as latent NPEs.
 * Here each country's `outbounds` array is preserved verbatim as raw
 * JSON for sco(), whatever shape its entries take.
 */
object SubscriptionParsing {

    /** One parsed server row: display name + raw outbounds array JSON. */
    data class ParsedServer(val name: String, val outboundsJson: String)

    data class ParseOutcome(
        val servers: List<ParsedServer>,
        /** Entries dropped because they were not usable server rows. */
        val skippedEntries: Int,
        /** Exact name+outbounds duplicates removed. */
        val duplicatesRemoved: Int,
    )

    /**
     * Parses the bja() `servers` string.
     *
     * Accepted shapes:
     *  - bare array: `[{"name": ..., "outbounds": [...]}, ...]`
     *  - whole-body fallback object: `{"configs": [...], "expire": ...}`
     *    (bja returns the full body when `configs` is empty/missing, so an
     *    object without a `configs` array is a failure, while an explicit
     *    empty `configs` array parses to an empty outcome)
     *
     * Returns null for blank/"err"/malformed payloads. Individual broken
     * entries (null, non-object, missing/empty outbounds) are skipped
     * instead of failing the whole update; a missing/blank/non-string
     * name falls back to "Server N".
     */
    fun parseServers(serversJson: String?): ParseOutcome? {
        val text = serversJson?.trim().orEmpty()
        if (text.isEmpty() || text == "err") return null
        val root = try {
            JsonParser.parseString(text)
        } catch (e: Exception) {
            return null
        }
        val array = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> {
                val configs = root.asJsonObject.get("configs") ?: return null
                if (!configs.isJsonArray) return null
                configs.asJsonArray
            }
            else -> return null
        }

        val servers = ArrayList<ParsedServer>()
        val seen = HashSet<Pair<String, String>>()
        var skipped = 0
        var duplicates = 0
        for ((index, element) in array.withIndex()) {
            if (!element.isJsonObject) {
                skipped++
                continue
            }
            val obj = element.asJsonObject
            val outboundsJson = normalizeOutbounds(obj)
            if (outboundsJson == null) {
                skipped++
                continue
            }
            val name = displayName(obj.get("name"), index)
            if (!seen.add(name to outboundsJson)) {
                duplicates++
                continue
            }
            servers.add(ParsedServer(name, outboundsJson))
        }
        return ParseOutcome(servers, skipped, duplicates)
    }

    private fun displayName(element: JsonElement?, index: Int): String {
        val raw = when {
            element == null || element.isJsonNull -> ""
            element.isJsonPrimitive -> element.asJsonPrimitive.let {
                if (it.isString) it.asString else it.toString()
            }
            else -> ""
        }
        // Trim ends and collapse runs of plain spaces/tabs; flag emoji and
        // other name content are preserved exactly.
        val cleaned = raw.trim().replace(Regex("[ \\t]+"), " ")
        return cleaned.ifEmpty { "Server ${index + 1}" }
    }

    /**
     * Normalizes one country entry to the outbounds-array JSON sco()
     * consumes, or null when the entry carries nothing convertible.
     *
     * The documented shape is {"name":..., "outbounds":[{address,class,
     * core,id,outbound:{}}]} and is preserved verbatim except that
     * country-level core/address/id/class are inherited by entries that
     * lack them (some panels put core/type at country level; dropping
     * them left proto/core blank on device). Also accepted: outbounds
     * as a single object or a JSON/link string, and a country that is
     * itself one outbound ({protocol|type,...}) or carries a single
     * "outbound"/"link"/"url" field. Entry scalar types (numeric id,
     * string class) pass through untouched — sco() coerces them like
     * the original Gson+gjson chain did.
     */
    fun normalizeOutbounds(country: JsonObject): String? {
        val outbounds = country.get("outbounds")
        val array: JsonArray = when {
            outbounds != null && outbounds.isJsonArray -> outbounds.asJsonArray
            outbounds != null && outbounds.isJsonObject ->
                JsonArray().apply { add(outbounds) }
            outbounds != null && outbounds.isJsonPrimitive && outbounds.asString.isNotBlank() ->
                JsonArray().apply { add(outbounds) }
            else -> {
                // Single-outbound country shapes.
                val single = country.get("outbound") ?: country.get("link")
                    ?: country.get("url") ?: country.get("config")
                when {
                    single != null && !single.isJsonNull ->
                        JsonArray().apply { add(country) }
                    country.has("protocol") || country.has("type") ->
                        JsonArray().apply { add(country) }
                    else -> return null
                }
            }
        }
        if (array.size() == 0) return null
        // Inherit country-level metadata into entries missing it.
        val inherited = listOf("core", "address", "id", "class")
            .filter { country.has(it) && !country.get(it).isJsonNull }
        if (inherited.isEmpty()) return array.toString()
        val copy = JsonArray()
        for (entry in array) {
            if (entry.isJsonObject) {
                val obj = entry.asJsonObject.deepCopy()
                for (key in inherited) {
                    if (!obj.has(key) || obj.get(key).isJsonNull) {
                        obj.add(key, country.get(key).deepCopy())
                    }
                }
                copy.add(obj)
            } else {
                copy.add(entry)
            }
        }
        return copy.toString()
    }

    /**
     * Protocol label derived from the raw outbounds JSON, used when a
     * sco() result has blank core/type (older stored lists, conversion
     * failure): first entry's core + outbound protocol/type/tag, or the
     * share-link scheme. Never includes hosts or credentials.
     */
    fun protoFallback(outboundsJson: String?): String {
        val root = try {
            JsonParser.parseString(outboundsJson.orEmpty())
        } catch (e: Exception) {
            return ""
        }
        val entry = when {
            root.isJsonArray && root.asJsonArray.size() > 0 -> root.asJsonArray[0]
            root.isJsonObject -> root
            root.isJsonPrimitive -> root
            else -> return ""
        }
        if (entry.isJsonPrimitive) return linkScheme(entry.asString)
        if (!entry.isJsonObject) return ""
        val obj = entry.asJsonObject
        val core = normalizeCoreName(stringField(obj, "core"))
        val outbound = obj.get("outbound")
        val type = when {
            outbound != null && outbound.isJsonObject -> listOf("protocol", "type", "tag")
                .firstNotNullOfOrNull { stringField(outbound.asJsonObject, it) }
            outbound != null && outbound.isJsonPrimitive -> linkScheme(outbound.asString)
                .ifEmpty { null }
            else -> listOf("protocol", "type", "tag")
                .firstNotNullOfOrNull { stringField(obj, it) }
        }
        return listOf(core, type).filter { !it.isNullOrBlank() }.joinToString("+")
    }

    /**
     * Canonical dispatch core for a sco() result, inferring when blank.
     * WireGuard detection comes FIRST (secretKey key, or type/protocol
     * field value "wireguard") so xray-shape WireGuard/Warp entries,
     * which carry both protocol and secretKey, take the WireGuard path.
     * Field values are matched structurally, never as a bare substring,
     * so a server named "wireguard" cannot false-positive. Precedence
     * matches Go inferCore and ConnectModeResolver.
     */
    fun resolveCore(core: String?, outboundJson: String?): String {
        normalizeCoreName(core)?.let { return it }
        val text = outboundJson.orEmpty()
        val obj = try {
            JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject
        } catch (e: Exception) {
            null
        }
        if (obj != null) {
            if (obj.has("secretKey")) return "wireguard"
            if (stringField(obj, "type")?.equals("wireguard", true) == true) {
                return "wireguard"
            }
            if (stringField(obj, "protocol")?.equals("wireguard", true) == true) {
                return "wireguard"
            }
            if (obj.has("protocol") || obj.has("streamSettings")) return "xray"
            return "singbox"
        }
        // Non-JSON fallback: match field values, not bare substrings.
        val wireguardField = Regex(
            """"(?:type|protocol)"\s*:\s*"wireguard"""",
            RegexOption.IGNORE_CASE
        )
        return when {
            text.contains("\"secretKey\"") || wireguardField.containsMatchIn(text) ->
                "wireguard"
            text.contains("\"protocol\"") || text.contains("\"streamSettings\"") -> "xray"
            else -> "singbox"
        }
    }

    fun normalizeCoreName(core: String?): String? =
        when (core?.trim()?.lowercase()) {
            "xray", "xray-core", "v2ray" -> "xray"
            "singbox", "sing-box", "sing_box", "sb" -> "singbox"
            "wireguard", "wg", "warp", "warp2s" -> "wireguard"
            else -> null
        }

    private fun stringField(obj: JsonObject, key: String): String? {
        val v = obj.get(key) ?: return null
        if (!v.isJsonPrimitive) return null
        return v.asString.trim().ifEmpty { null }
    }

    private fun linkScheme(text: String): String {
        val scheme = text.substringBefore("://", "").lowercase()
        return if (scheme in setOf("vless", "vmess", "trojan", "ss", "hysteria2", "hy2", "tuic")) {
            if (scheme == "ss") "shadowsocks" else scheme
        } else {
            ""
        }
    }

    /**
     * Redacted structure summary for diagnostics: JSON keys, value
     * types and array lengths only — no values, so a shared log can
     * pinpoint the server shape without leaking hosts or secrets.
     */
    fun shapeSummary(json: String?): String {
        val root = try {
            JsonParser.parseString(json.orEmpty())
        } catch (e: Exception) {
            val text = json.orEmpty().trim()
            return if (text.contains("://")) "link(${linkScheme(text)})"
            else "unparseable(${text.length})"
        }
        return shapeOf(root, 0)
    }

    private fun shapeOf(element: JsonElement, depth: Int): String {
        if (depth > 3) return "…"
        return when {
            element.isJsonNull -> "null"
            element.isJsonArray -> {
                val arr = element.asJsonArray
                if (arr.size() == 0) "array[0]"
                else "array[${arr.size()}] of ${shapeOf(arr[0], depth + 1)}"
            }
            element.isJsonObject -> element.asJsonObject.entrySet()
                .sortedBy { it.key }
                .joinToString(",", "{", "}") { "${it.key}:${shapeOf(it.value, depth + 1)}" }
            element.isJsonPrimitive -> {
                val prim = element.asJsonPrimitive
                when {
                    prim.isString -> {
                        val scheme = linkScheme(prim.asString)
                        if (scheme.isNotEmpty()) "link($scheme)"
                        else "string(${prim.asString.length})"
                    }
                    prim.isNumber -> "number"
                    prim.isBoolean -> "bool"
                    else -> "primitive"
                }
            }
            else -> "unknown"
        }
    }

    /**
     * Index of the previously selected server in a freshly parsed list
     * (which includes the Auto Connect row at position 0): exact
     * name+outbounds identity first, then name alone, then the previous
     * position clamped into range. Duplicate names therefore keep the
     * selection on the same config, not merely the first namesake.
     */
    fun selectionIndex(
        servers: List<ParsedServer>,
        previousName: String?,
        previousOutboundsJson: String?,
        previousPos: Int,
    ): Int {
        // +1: position 0 is the Auto Connect row, not part of [servers].
        val identity = servers.indexOfFirst {
            it.name == previousName && it.outboundsJson == previousOutboundsJson
        }
        if (identity >= 0) return identity + 1
        val byName = servers.indexOfFirst { it.name == previousName }
        if (byName >= 0) return byName + 1
        return previousPos.coerceIn(0, servers.size)
    }

    /**
     * Sanitizes one bla() display string (expire/size). Returns null for
     * missing/blank values and the "bad"/"err" error sentinels, so a
     * failed fetch can never overwrite good stored values with "bad".
     */
    fun sanitizeDisplay(value: String?): String? {
        val cleaned = value?.trim().orEmpty()
        if (cleaned.isEmpty() || cleaned.equals("bad", true) ||
            cleaned.equals("err", true)
        ) {
            return null
        }
        return cleaned
    }

    /**
     * A traffic/expiry update worth applying and persisting, or null when
     * the bla() result carries no usable values (server error, empty
     * body). A single usable field is enough — e.g. an expiry date with
     * an empty size on an unlimited plan — the other field then keeps
     * its previous value via the caller's fallback.
     */
    fun trafficUpdate(expire: String?, size: String?): Pair<String?, String?>? {
        val cleanExpire = sanitizeDisplay(expire)
        val cleanSize = sanitizeDisplay(size)
        if (cleanExpire == null && cleanSize == null) return null
        return cleanExpire to cleanSize
    }

    /**
     * Protocol display string for a sco() result, e.g.
     * "singbox+vless 1-42" (list) or "singbox+vless+42" (tile).
     * Blank core/type parts are dropped instead of rendering
     * "null+null"-style placeholders.
     */
    fun formatProto(
        core: String?,
        type: String?,
        glass: Long,
        id: Long,
        tileStyle: Boolean,
    ): String {
        val head = listOf(core, type)
            .map { it?.trim().orEmpty() }
            .filter { it.isNotEmpty() }
            .joinToString("+")
        return if (tileStyle) {
            listOf(head, id.toString()).filter { it.isNotEmpty() }.joinToString("+")
        } else {
            if (head.isEmpty()) "" else "$head $glass-$id"
        }
    }
}
