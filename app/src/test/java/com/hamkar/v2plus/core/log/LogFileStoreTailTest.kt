package com.hamkar.v2plus.core.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Bounded tail-read expectations for [LogFileStore.readTailLines]. */
class LogFileStoreTailTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun storeWith(lines: List<String>, maxBytes: Long = 2L * 1024 * 1024): LogFileStore {
        val store = LogFileStore(tmp.root, maxBytes)
        store.open()
        lines.forEach { store.append(it) }
        store.flush()
        return store
    }

    @Test
    fun tail_returnsLastLinesOldestFirst() {
        val store = storeWith((1..100).map { "line-$it" })
        assertEquals((91..100).map { "line-$it" }, store.readTailLines(10))
    }

    @Test
    fun tail_moreThanStored_returnsAll() {
        val store = storeWith(listOf("a", "b", "c"))
        assertEquals(listOf("a", "b", "c"), store.readTailLines(800))
    }

    @Test
    fun tail_emptyStore_returnsEmpty() {
        val store = LogFileStore(tmp.root)
        store.open()
        assertTrue(store.readTailLines(800).isEmpty())
    }

    @Test
    fun tail_largeFile_partialFirstLineDropped() {
        // >512 KiB of log: the bounded seek lands mid-line; the
        // partial line must be dropped, not returned truncated.
        val filler = "x".repeat(200)
        val lines = (1..4000).map { "line-$it-$filler" }
        val store = storeWith(lines)
        val tail = store.readTailLines(800)
        assertEquals(800, tail.size)
        assertEquals(lines.last(), tail.last())
        assertTrue(tail.all { it in lines })
    }

    @Test
    fun tail_spansRotationBackup() {
        // Small cap forces rotation into app.log.1; tail must span both.
        val store = storeWith((1..200).map { "line-$it-padding-padding" }, maxBytes = 2048)
        val tail = store.readTailLines(50)
        assertEquals(50, tail.size)
        assertEquals("line-200-padding-padding", tail.last())
        assertTrue(File(tmp.root, "app.log.1").exists())
    }
}
