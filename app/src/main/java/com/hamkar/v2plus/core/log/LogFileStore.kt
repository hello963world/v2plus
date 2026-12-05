package com.hamkar.v2plus.core.log

import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter

/**
 * Append-only rotating log file: `app.log` plus one backup
 * `app.log.1`, each capped at [maxBytes] (default 2 MiB, so at most
 * ~4 MiB on disk). Pure java.io so rotation is unit-testable.
 *
 * Writes are synchronized; the writer is flushed on demand via
 * [flush] (the logger flushes on WARN and above, and on crash), so
 * the tail that explains a crash survives process death.
 */
class LogFileStore(
    private val dir: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    private val currentFile = File(dir, FILE_NAME)
    private val backupFile = File(dir, "$FILE_NAME.1")
    private var writer: BufferedWriter? = null
    private var currentBytes: Long = 0

    @Synchronized
    fun open() {
        try {
            dir.mkdirs()
            currentBytes = if (currentFile.exists()) currentFile.length() else 0
            writer = BufferedWriter(FileWriter(currentFile, true))
        } catch (e: Exception) {
            writer = null
        }
    }

    @Synchronized
    fun append(line: String) {
        val w = writer ?: return
        try {
            val bytes = line.toByteArray(Charsets.UTF_8).size + 1L
            if (currentBytes > 0 && currentBytes + bytes > maxBytes) {
                rotate()
            }
            val active = writer ?: return
            active.write(line)
            active.newLine()
            currentBytes += bytes
        } catch (e: Exception) {
            // Logging must never crash the app.
        }
    }

    @Synchronized
    fun flush() {
        try {
            writer?.flush()
        } catch (e: Exception) {
            // ignore
        }
    }

    @Synchronized
    fun clear() {
        try {
            writer?.close()
        } catch (e: Exception) {
            // ignore
        }
        writer = null
        try {
            currentFile.delete()
            backupFile.delete()
        } catch (e: Exception) {
            // ignore
        }
        currentBytes = 0
        open()
    }

    /** Full stored text, oldest (backup) first. */
    @Synchronized
    fun readAll(): String {
        flush()
        val sb = StringBuilder()
        try {
            if (backupFile.exists()) sb.append(backupFile.readText())
            if (currentFile.exists()) sb.append(currentFile.readText())
        } catch (e: Exception) {
            // return what we have
        }
        return sb.toString()
    }

    /**
     * Last [maxLines] stored lines, oldest first.
     *
     * Bounded tail read: this runs on the main thread in AppLog.init
     * at every cold start, and the previous implementation read and
     * split both rotation files whole (up to ~4 MiB) just to keep
     * the last 800 lines. Now only the last [TAIL_READ_BYTES] of the
     * current file are read (plus the backup's tail only if the
     * current file alone does not hold enough lines).
     */
    @Synchronized
    fun readTailLines(maxLines: Int): List<String> {
        flush()
        val current = readFileTailLines(currentFile, maxLines)
        if (current.size >= maxLines) return current
        val backup = readFileTailLines(backupFile, maxLines - current.size)
        return backup + current
    }

    private fun readFileTailLines(file: File, maxLines: Int): List<String> {
        if (maxLines <= 0 || !file.isFile) return emptyList()
        return try {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val length = raf.length()
                if (length == 0L) return emptyList()
                val start = maxOf(0L, length - TAIL_READ_BYTES)
                raf.seek(start)
                val buffer = ByteArray((length - start).toInt())
                raf.readFully(buffer)
                var text = String(buffer, Charsets.UTF_8)
                if (start > 0) {
                    // Drop the partial first line (and any partial
                    // UTF-8 sequence at its head) cut by the seek.
                    val firstNewline = text.indexOf('\n')
                    if (firstNewline < 0) return emptyList()
                    text = text.substring(firstNewline + 1)
                }
                val lines = text.split('\n').filter { it.isNotEmpty() }
                if (lines.size <= maxLines) lines
                else lines.subList(lines.size - maxLines, lines.size)
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun rotate() {
        try {
            writer?.flush()
            writer?.close()
        } catch (e: Exception) {
            // ignore
        }
        writer = null
        try {
            if (backupFile.exists()) backupFile.delete()
            if (currentFile.exists()) currentFile.renameTo(backupFile)
        } catch (e: Exception) {
            // ignore
        }
        currentBytes = 0
        open()
    }

    companion object {
        const val FILE_NAME = "app.log"
        const val DEFAULT_MAX_BYTES = 2L * 1024 * 1024

        /** 800 typical lines fit well inside 512 KiB. */
        private const val TAIL_READ_BYTES = 512L * 1024
    }
}
