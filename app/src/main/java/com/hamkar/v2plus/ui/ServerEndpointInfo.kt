package com.hamkar.v2plus.ui

import com.hamkar.v2plus.types.ServerConfig
import java.net.InetAddress

/**
 * Destination identity for the home Selected card: which
 * datacenter/brand a server belongs to, and the address its
 * endpoint resolves to.
 *
 * Brand/host come straight from [BrandResolver] — the same source
 * the locations rows use, so the card and the rows never disagree.
 *
 * The IP needs one honest caveat: the core does NOT report back
 * the remote address it dialed. The connection-state broadcast
 * (VPNService.ACTION_CONNECTION_INFO) carries only the state, and
 * neither CoreDispatcher nor the Go glue exposes a connected-peer
 * address. What can be known on the Kotlin side is the address
 * the endpoint host resolves to on this device's network — which
 * is also the network the (TUN-excluded) app process dials out
 * on. [destinationIpForHost] therefore resolves the endpoint host
 * at connect time and the card labels the result "Server IP":
 * the endpoint's resolved address, never a fabricated value. When
 * the endpoint is already an IP literal it is shown as-is.
 */
object ServerEndpointInfo {

    /**
     * Injectable DNS seam. Production resolves through the
     * platform resolver; tests substitute a fixture so no real
     * DNS lookup ever happens on the test path.
     */
    fun interface HostResolver {
        /** First resolved address for [host], or null. */
        fun resolve(host: String): String?
    }

    @Volatile
    var hostResolver: HostResolver = HostResolver { host ->
        try {
            InetAddress.getByName(host)?.hostAddress
        } catch (e: Exception) {
            null
        }
    }

    /** Resolved brand for [config], or null when none is identifiable. */
    fun brandOf(config: ServerConfig): BrandResolver.Brand? =
        BrandResolver.resolve(config.name, config.outbounds)

    /** Endpoint host of [config]'s first outbound (name or IP literal). */
    fun hostOf(config: ServerConfig): String? =
        BrandResolver.endpointHost(config.outbounds)

    /** True when [host] is already an IP literal (v4 dotted quad, or any IPv6 form, brackets optional). */
    fun isIpLiteral(host: String): Boolean {
        val bare = host.removeSurrounding("[", "]")
        // Any colon means an IPv6 literal (hosts never contain one).
        if (bare.contains(':')) return true
        val parts = bare.split('.')
        return parts.size == 4 && parts.all { part ->
            part.isNotEmpty() && part.length <= 3 &&
                part.all { it.isDigit() } && part.toInt() in 0..255
        }
    }

    /**
     * The destination address to display for endpoint [host]: the
     * literal itself when the endpoint is an IP, otherwise the
     * address the host resolves to via [hostResolver]. Null when
     * resolution fails. Blocking (DNS) — call off the main thread.
     */
    fun destinationIpForHost(host: String): String? {
        val bare = host.removeSurrounding("[", "]")
        return if (isIpLiteral(bare)) bare else hostResolver.resolve(bare)
    }

    /** [destinationIpForHost] for [config]'s endpoint, or null when it has none. */
    fun destinationIp(config: ServerConfig): String? =
        hostOf(config)?.let { destinationIpForHost(it) }
}
