package com.hamkar.v2plus.types

import com.google.gson.JsonArray
import com.google.gson.annotations.SerializedName

/** One country group in the subscription server list (Gson model of the bja() payload). */
class CountryConf {
    var name: String = ""

    var outbounds: List<OutboundEntry> = emptyList()
}

/** One outbound entry inside a [CountryConf]. The outbound JSON itself stays opaque. */
class OutboundEntry {
    var address: String = ""

    @SerializedName("class")
    var classification: Int = 0

    var core: String = ""

    var id: Long = 0L

    var outbound: JsonArray = JsonArray()
}
