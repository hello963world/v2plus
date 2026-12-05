package com.hamkar.v2plus.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shape tolerance for real subscription payloads (device log v1.2.2). */
class SubscriptionShapesTest {

    private val singbox =
        """{"type":"vless","server":"203.0.113.10","server_port":443,"uuid":"00000000-0000-0000-0000-000000000000"}"""

    @Test
    fun numericIdAndStringClassSurviveParsing() {
        val outcome = SubscriptionParsing.parseServers(
            """[{"name":"SE","outbounds":[{"address":"h:443","class":"1","core":"singbox","id":7,"outbound":$singbox}]}]"""
        )
        assertNotNull(outcome)
        assertEquals(1, outcome!!.servers.size)
        assertTrue(outcome.servers[0].outboundsJson.contains("\"id\":7"))
    }

    @Test
    fun countryLevelCoreInheritedByEntries() {
        val outcome = SubscriptionParsing.parseServers(
            """[{"name":"FI","core":"xray","outbounds":[{"id":1,"outbound":{"protocol":"vless","settings":{}}}]}]"""
        )
        assertNotNull(outcome)
        assertTrue(outcome!!.servers[0].outboundsJson.contains("\"core\":\"xray\""))
    }

    @Test
    fun outboundsObjectAndSingleOutboundCountry() {
        val asObject = SubscriptionParsing.parseServers(
            """[{"name":"A","outbounds":{"core":"singbox","id":1,"outbound":$singbox}}]"""
        )
        assertEquals(1, asObject!!.servers.size)
        val single = SubscriptionParsing.parseServers(
            """[{"name":"B","core":"singbox","id":2,"outbound":$singbox}]"""
        )
        assertEquals(1, single!!.servers.size)
        val raw = SubscriptionParsing.parseServers(
            """[{"name":"C","type":"vless","server":"203.0.113.10","server_port":443}]"""
        )
        assertEquals(1, raw!!.servers.size)
        assertNull(SubscriptionParsing.parseServers("""[{"name":"D"}]""")?.servers?.firstOrNull())
    }

    @Test
    fun protoFallbackFromEveryShape() {
        assertEquals(
            "singbox+vless",
            SubscriptionParsing.protoFallback(
                """[{"core":"singbox","id":1,"outbound":$singbox}]"""
            )
        )
        assertEquals(
            "xray+vless",
            SubscriptionParsing.protoFallback(
                """[{"core":"xray","outbound":{"protocol":"vless","settings":{}}}]"""
            )
        )
        assertEquals(
            "vless",
            SubscriptionParsing.protoFallback("""[{"outbound":$singbox}]""")
        )
        assertEquals(
            "trojan",
            SubscriptionParsing.protoFallback("""["trojan://secret@203.0.113.10:443#x"]""")
        )
        assertEquals("", SubscriptionParsing.protoFallback("[]"))
        assertEquals("", SubscriptionParsing.protoFallback(null))
    }

    @Test
    fun resolveCoreInfersWhenBlank() {
        assertEquals("xray", SubscriptionParsing.resolveCore("", """{"protocol":"vless"}"""))
        assertEquals("singbox", SubscriptionParsing.resolveCore(null, singbox))
        assertEquals("singbox", SubscriptionParsing.resolveCore("sing-box", singbox))
        assertEquals("wireguard", SubscriptionParsing.resolveCore("wg", "{}"))
        assertEquals("xray", SubscriptionParsing.resolveCore("xray", singbox))
        // WireGuard precedence: xray-shape WG carries protocol+secretKey.
        assertEquals(
            "wireguard",
            SubscriptionParsing.resolveCore(
                "",
                """{"protocol":"wireguard","settings":{"secretKey":"x"}}"""
            )
        )
        assertEquals(
            "wireguard",
            SubscriptionParsing.resolveCore("", """{"type":"wireguard"}""")
        )
        // No bare-substring false positive from a name/tag value.
        assertEquals(
            "singbox",
            SubscriptionParsing.resolveCore(
                "",
                """{"type":"vless","tag":"wireguard"}"""
            )
        )
        assertEquals(
            "xray",
            SubscriptionParsing.resolveCore(
                "",
                """{"protocol":"vless","tag":"wireguard"}"""
            )
        )
    }

    @Test
    fun shapeSummaryNeverLeaksValues() {
        val summary = SubscriptionParsing.shapeSummary(
            """[{"address":"203.0.113.10:443","class":1,"core":"singbox","id":7,""" +
                """"outbound":{"type":"vless","uuid":"00000000-0000-0000-0000-000000000000","password":"hunter2"}}]"""
        )
        for (leak in listOf("203.0.113", "00000000", "hunter2", "vless", "singbox")) {
            assertFalse("leaks $leak: $summary", summary.contains(leak))
        }
        assertTrue(summary.contains("array[1]"))
        assertTrue(summary.contains("outbound:{"))
        assertTrue(summary.contains("uuid:string"))
        val link = SubscriptionParsing.shapeSummary("""["vless://uuid@host:443#x"]""")
        assertTrue(link.contains("link(vless)"))
        assertFalse(link.contains("host"))
    }
}
