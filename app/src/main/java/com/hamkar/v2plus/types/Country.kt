package com.hamkar.v2plus.types

import androidx.annotation.DrawableRes

/** A country shown in the server list, keyed in the country map by its flag emoji. */
class Country(
    @DrawableRes var resource: Int,
    var name: String,
)
