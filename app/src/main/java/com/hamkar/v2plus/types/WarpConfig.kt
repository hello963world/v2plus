package com.hamkar.v2plus.types

import java.io.Serializable

/** WARP settings returned by the subscription endpoint (Libv2ray.bja). */
class WarpConfig(
    var isEnabled: Boolean,
    var ipv4: Boolean,
    var ipv6: Boolean,
    var ipScanEnabled: Boolean,
) : Serializable {

    companion object {
        private const val serialVersionUID: Long = 7690243095477769854L
    }
}
