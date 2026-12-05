package com.hamkar.v2plus.core

import io.nekohasekai.libbox.NetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.StringIterator

/** StringIterator over a fixed list (OverrideOptions, interface fields). */
class StringArrayIterator(items: List<String>) : StringIterator {
    private val iterator = items.iterator()
    private val size = items.size

    override fun len(): Int = size

    override fun hasNext(): Boolean = iterator.hasNext()

    override fun next(): String = iterator.next()
}

/** NetworkInterfaceIterator over a fixed list (PlatformInterface.getInterfaces). */
class NetworkInterfaceArrayIterator(
    items: List<NetworkInterface>,
) : NetworkInterfaceIterator {
    private val iterator = items.iterator()

    override fun hasNext(): Boolean = iterator.hasNext()

    override fun next(): NetworkInterface = iterator.next()
}
