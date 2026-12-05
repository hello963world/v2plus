package com.hamkar.v2plus.ui

import com.google.gson.JsonElement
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
            val outbounds = obj.get("outbounds")
            if (outbounds == null || !outbounds.isJsonArray || outbounds.asJsonArray.size() == 0) {
                skipped++
                continue
            }
            val name = displayName(obj.get("name"), index)
            // Preserve the outbounds array byte-for-byte (entry shapes —
            // id as string/number, outbound as object/array — pass
            // through to sco() untouched).
            val outboundsJson = outbounds.toString()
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
