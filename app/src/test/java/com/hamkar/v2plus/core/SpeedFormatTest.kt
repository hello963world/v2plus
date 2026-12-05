package com.hamkar.v2plus.core

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Round-2 QA: upload/download speed formatting for the foreground
 * notification (B/s -> KB/s -> MB/s -> GB/s boundaries).
 *
 * The formatter is being added by the notification agent in parallel,
 * so this test discovers it reflectively instead of compiling against
 * a guessed API. Expected shape: a pure function
 * `(Long) -> String` (bytes per second in, human rate out) named
 * formatSpeed / formatRate / formatBytesPerSecond / formatTraffic /
 * format on a SpeedFormat / NotificationSpeed / TrafficFormat /
 * SpeedFormatter type (object or companion), or on CoreDispatcher's
 * companion. If none exists yet the test fails with that message —
 * RED before integration, GREEN once the formatter lands under any
 * of those names. Integration: if the formatter lands under a
 * different name, add it to [CANDIDATES] here.
 */
class SpeedFormatTest {

    private fun discoverFormatter(): (Long) -> String {
        for ((className, methodNames) in CANDIDATES) {
            val cls = try {
                Class.forName(className)
            } catch (e: ClassNotFoundException) {
                continue
            }
            // Kotlin object / companion instance, if present.
            val instance: Any? = try {
                cls.getField("INSTANCE").get(null)
            } catch (e: Exception) {
                null
            }
            for (name in methodNames) {
                val method: Method = try {
                    cls.getMethod(name, Long::class.javaPrimitiveType)
                } catch (e: NoSuchMethodException) {
                    try {
                        cls.getMethod(name, Long::class.javaObjectType)
                    } catch (e2: NoSuchMethodException) {
                        continue
                    }
                }
                if (method.returnType != String::class.java) continue
                val target = if (Modifier.isStatic(method.modifiers)) null else instance
                if (!Modifier.isStatic(method.modifiers) && target == null) continue
                return { value -> method.invoke(target, value) as String }
            }
        }
        fail(
            "No speed formatter found yet (expected a pure (Long)->String " +
                "formatSpeed/formatRate on SpeedFormat/NotificationSpeed/" +
                "TrafficFormat/SpeedFormatter/CoreDispatcher companion). " +
                "Notification agent: add the formatter or extend CANDIDATES."
        )
        error("unreachable")
    }

    private fun assertFormat(
        format: (Long) -> String,
        bytesPerSec: Long,
        pattern: Regex,
    ) {
        val actual = format(bytesPerSec)
        assertTrue(
            "formatSpeed($bytesPerSec) = \"$actual\", expected match $pattern",
            pattern.matches(actual.trim()),
        )
    }

    @Test
    fun speedFormatting_boundaries() {
        val format = discoverFormatter()
        // Bytes per second below 1 KiB stay in B/s.
        assertFormat(format, 0L, Regex("""0(\.0+)?\s*B/s"""))
        assertFormat(format, 512L, Regex("""512(\.0+)?\s*B/s"""))
        assertFormat(format, 1023L, Regex("""1023(\.0+)?\s*B/s"""))
        // KiB/s range.
        assertFormat(format, 1024L, Regex("""1(\.0+)?\s*KB/s"""))
        assertFormat(format, 1536L, Regex("""1\.5\s*KB/s"""))
        assertFormat(format, 512L * 1024, Regex("""512(\.0+)?\s*KB/s"""))
        // MiB/s range.
        assertFormat(format, 1024L * 1024, Regex("""1(\.0+)?\s*MB/s"""))
        assertFormat(format, 5L * 1024 * 1024 + 512L * 1024, Regex("""5\.5\s*MB/s"""))
        assertFormat(format, 100L * 1024 * 1024, Regex("""100(\.0+)?\s*MB/s"""))
        // GiB/s range.
        assertFormat(format, 1024L * 1024 * 1024, Regex("""1(\.0+)?\s*GB/s"""))
    }

    private companion object {
        val METHOD_NAMES = listOf(
            "formatSpeed", "formatRate", "formatBytesPerSecond",
            "formatTraffic", "format",
        )
        val CANDIDATES: List<Pair<String, List<String>>> = listOf(
            "com.hamkar.v2plus.core.VpnNotification",
            "com.hamkar.v2plus.core.SpeedFormat",
            "com.hamkar.v2plus.core.NotificationSpeed",
            "com.hamkar.v2plus.core.TrafficFormat",
            "com.hamkar.v2plus.core.SpeedFormatter",
            "com.hamkar.v2plus.core.CoreDispatcher\$Companion",
            "com.hamkar.v2plus.bg.SpeedFormat",
            "com.hamkar.v2plus.bg.NotificationSpeed",
            "com.hamkar.v2plus.ui.SpeedFormat",
        ).map { it to METHOD_NAMES }
    }
}
