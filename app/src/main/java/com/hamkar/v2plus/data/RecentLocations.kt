package com.hamkar.v2plus.data

import com.hamkar.v2plus.types.ServerConfig

/**
 * Recently used locations (ExpressVPN "Recent Locations"): the last
 * few servers the user actually connected to, most recent first.
 * Pure encode/decode/record logic; persistence lives in
 * [SettingsStore.recentLocationKeys].
 *
 * A location is keyed by a hash of name+outbounds so the same server
 * is recognised after a subscription update reorders the list, and
 * no server name/address is stored in the key itself.
 */
object RecentLocations {

    const val MAX_RECENT = 10
    private const val SEPARATOR = "\n"

    fun keyFor(config: ServerConfig): String {
        var hash = config.name.hashCode().toLong()
        hash = hash * 31 + config.outbounds.hashCode()
        return hash.toString(16)
    }

    fun encode(keys: List<String>): String =
        keys.filter { it.isNotBlank() }.distinct().take(MAX_RECENT)
            .joinToString(SEPARATOR)

    fun decode(raw: String?): List<String> =
        raw.orEmpty().split(SEPARATOR)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_RECENT)

    /** Move [key] to the front, dropping duplicates and overflow. */
    fun record(keys: List<String>, key: String): List<String> =
        (listOf(key) + keys.filter { it != key }).take(MAX_RECENT)
}
