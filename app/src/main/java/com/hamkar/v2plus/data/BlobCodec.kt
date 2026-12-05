package com.hamkar.v2plus.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream

/**
 * The original app's blob encoding: an object graph is written with Java
 * Serialization, then every byte of the stream is stored as two characters
 * in 'a'..'p' (high nibble first). Kept byte-compatible so blobs written by
 * the original app still decode.
 */
object BlobCodec {

    /**
     * Upper bound on an encoded blob. Real config/app lists are far
     * below this; anything larger is corrupt or hostile and decoding
     * it (Java deserialization of an unbounded graph) risks OOM in
     * Application.onCreate, i.e. a launch crash loop.
     */
    const val MAX_ENCODED_CHARS = 8 * 1024 * 1024

    fun serialize(value: Any): String {
        val buffer = ByteArrayOutputStream()
        ObjectOutputStream(buffer).use { it.writeObject(value) }
        val bytes = buffer.toByteArray()
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append('a' + (v shr 4))
            out.append('a' + (v and 0x0F))
        }
        return out.toString()
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> deserialize(encoded: String?): T? {
        if (encoded.isNullOrEmpty() || encoded.length % 2 != 0 ||
            encoded.length > MAX_ENCODED_CHARS
        ) return null
        return try {
            val bytes = ByteArray(encoded.length / 2)
            for (i in bytes.indices) {
                val hi = encoded[i * 2] - 'a'
                val lo = encoded[i * 2 + 1] - 'a'
                if (hi !in 0..15 || lo !in 0..15) return null
                bytes[i] = ((hi shl 4) or lo).toByte()
            }
            ObjectInputStream(ByteArrayInputStream(bytes)).use { it.readObject() as T }
        } catch (e: Throwable) {
            // Includes Errors from a corrupt stream (bad class,
            // huge graph): a stored blob must never crash startup.
            null
        }
    }
}
