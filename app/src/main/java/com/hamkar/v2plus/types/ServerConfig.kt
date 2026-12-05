package com.hamkar.v2plus.types

import java.io.Serializable

/**
 * One user-selectable server entry in the config list.
 *
 * Persisted through Java Serialization (see BlobCodec), so the
 * serialVersionUID and field names/types must stay exactly as in the
 * original app for stored blobs to remain readable.
 */
class ServerConfig(
    var name: String,
    var outbounds: String,
) : Serializable {

    /** Last measured latency in ms; 0 = not measured yet. */
    var pingVal: Long = 0L

    /** Display string describing the core/protocol, e.g. "singbox+vless 1.5-42". */
    var proto: String = ""

    companion object {
        private const val serialVersionUID: Long = 7690243095477735833L
    }
}
