package com.hamkar.v2plus.core

/**
 * Which core owns the protocol side of a connection. sing-box always
 * owns the TUN; xray/Warp run as local SOCKS upstreams.
 *
 * The mode normally comes from sco's `core` field, but real
 * subscription payloads have been observed with that field blank
 * (device log, v1.2.2: `proto=`/`core=` empty for every server), and
 * server-supplied values may use alias spellings. Resolution must
 * therefore never fail: normalize known aliases, and when the core
 * field is blank or unknown, infer the dialect from the converted
 * outbound JSON itself:
 *  - xray dialect carries a top-level `"protocol"` key;
 *  - WireGuard carries `"type":"wireguard"` (sing-box shape) or
 *    `"secretKey"` (xray shape, checked before `"protocol"` since
 *    xray WireGuard has both);
 *  - everything else is the sing-box dialect (the historical default).
 */
enum class ConnectMode { SINGBOX, XRAY, WIREGUARD }

object ConnectModeResolver {

    fun resolve(coreType: String?, outboundJson: String?): ConnectMode {
        when (coreType?.trim()?.lowercase()) {
            "singbox", "sing-box", "sing_box", "sb" -> return ConnectMode.SINGBOX
            "xray", "v2ray", "xray-core" -> return ConnectMode.XRAY
            "wireguard", "wg", "warp" -> return ConnectMode.WIREGUARD
        }
        val outbound = outboundJson.orEmpty()
        return when {
            outbound.contains("\"secretKey\"") -> ConnectMode.WIREGUARD
            Regex(
                """"(?:type|protocol)"\s*:\s*"wireguard"""",
                RegexOption.IGNORE_CASE
            ).containsMatchIn(outbound) ->
                ConnectMode.WIREGUARD
            outbound.contains("\"protocol\"") -> ConnectMode.XRAY
            else -> ConnectMode.SINGBOX
        }
    }
}
