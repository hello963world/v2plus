package com.hamkar.v2plus.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BlobCodecTest {

    @Test
    fun roundTrip() {
        val value = arrayListOf("a", "b")
        val decoded = BlobCodec.deserialize<ArrayList<String>>(BlobCodec.serialize(value))
        assertEquals(value, decoded)
    }

    @Test
    fun corruptAndOversizedReturnNull() {
        assertNull(BlobCodec.deserialize<Any>(null))
        assertNull(BlobCodec.deserialize<Any>(""))
        assertNull(BlobCodec.deserialize<Any>("abc")) // odd length
        assertNull(BlobCodec.deserialize<Any>("zz")) // outside a..p
        assertNull(BlobCodec.deserialize<Any>("aaaa")) // not a serial stream
        assertNull(
            BlobCodec.deserialize<Any>("a".repeat(BlobCodec.MAX_ENCODED_CHARS + 2)),
        )
    }
}
