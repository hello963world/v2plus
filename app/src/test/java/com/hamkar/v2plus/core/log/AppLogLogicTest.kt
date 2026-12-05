package com.hamkar.v2plus.core.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AppLogLogicTest {

    @Test
    fun redactsSubscriptionToken() {
        val token = "0123456789abcdef0123456789abcdef"
        val out = LogRedactor.redact("GET https://sr3.example.com/?token=$token done")
        assertFalse(out.contains(token))
        assertTrue(out.contains("<redacted>") || out.contains("<token>"))
    }

    @Test
    fun redactsUuidAndPasswordAndAuthorization() {
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        val out = LogRedactor.redact(
            "uuid=$uuid \"password\": \"hunter2\" Authorization: Bearer abc.def.ghi"
        )
        assertFalse(out.contains(uuid))
        assertFalse(out.contains("hunter2"))
        assertFalse(out.contains("abc.def.ghi"))
        assertTrue(out.contains("<uuid>"))
    }

    @Test
    fun keepsDiagnosticTextReadable() {
        val out = LogRedactor.redact("connect failed: server=Germany proto=singbox+vless delay=-1")
        assertEquals("connect failed: server=Germany proto=singbox+vless delay=-1", out)
    }

    @Test
    fun rotationCapsFilesAndKeepsTail() {
        val dir = Files.createTempDirectory("logstore-test").toFile()
        try {
            val store = LogFileStore(dir, maxBytes = 1024)
            store.open()
            repeat(200) { i -> store.append("line-$i " + "x".repeat(40)) }
            store.flush()
            val current = File(dir, LogFileStore.FILE_NAME)
            val backup = File(dir, LogFileStore.FILE_NAME + ".1")
            assertTrue(current.length() <= 1024 + 64)
            assertTrue(!backup.exists() || backup.length() <= 1024 + 64)
            val tail = store.readTailLines(5)
            assertEquals(5, tail.size)
            assertTrue(tail.last().startsWith("line-199"))
            store.clear()
            assertEquals("", store.readAll())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun reportHeaderHasFieldsAndNoSecrets() {
        val header = DiagnosticReport.buildHeader(
            linkedMapOf(
                "app" to "V2PLUS 1.2.1 (code 4)",
                "selectedServer" to "Germany [singbox+vless]",
                "subscription" to "present (redacted)",
            )
        )
        assertTrue(header.contains("V2PLUS diagnostic report"))
        assertTrue(header.contains("app: V2PLUS 1.2.1 (code 4)"))
        assertTrue(header.contains("selectedServer: Germany"))
        assertFalse(header.contains("0123456789abcdef0123456789abcdef"))
    }

    @Test
    fun entryFormatParsesBack() {
        val entry = LogEntry(1765000000123L, LogLevel.ERROR, "Core", "main", "boom")
        val parsed = LogEntry.parse(entry.format())
        assertEquals(LogLevel.ERROR, parsed?.level)
        assertEquals("Core", parsed?.tag)
        assertEquals("main", parsed?.thread)
        assertEquals("boom", parsed?.message)
    }
}
