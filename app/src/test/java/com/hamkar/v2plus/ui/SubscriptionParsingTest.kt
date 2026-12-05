package com.hamkar.v2plus.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionParsingTest {

    @Test
    fun parseServers_bareArrayPreservesOutboundsVerbatim() {
        val outcome = SubscriptionParsing.parseServers(
            """
            [
              {"name":"🇩🇪 Germany 1","outbounds":[
                {"address":"de.example.com:443","class":1,"core":"singbox","id":42,
                 "outbound":{"type":"vless","server":"de.example.com","server_port":443}}
              ]},
              {"name":"🇮🇷 Iran 1","outbounds":[
                {"address":"ir.example.com:8443","class":2,"core":"xray","id":"7",
                 "outbound":[{"protocol":"vless"}]}
              ]}
            ]
            """.trimIndent()
        )
        assertEquals(2, outcome!!.servers.size)
        assertEquals("🇩🇪 Germany 1", outcome.servers[0].name)
        // Object-form outbound and numeric id survive untouched for sco().
        assertTrue(outcome.servers[0].outboundsJson.contains("\"outbound\":{\"type\":\"vless\""))
        // String id and array-form outbound (the old Gson model rejected
        // the object form and could choke on the string id) also pass.
        assertTrue(outcome.servers[1].outboundsJson.contains("\"id\":\"7\""))
        assertEquals(0, outcome.skippedEntries)
        assertEquals(0, outcome.duplicatesRemoved)
    }

    @Test
    fun parseServers_wholeBodyFallbackObject() {
        val outcome = SubscriptionParsing.parseServers(
            """{"configs":[{"name":"NL","outbounds":[{"id":1}]}],""" +
                """"expire":"2027-01-01","size":"1 GB","hash":"abc"}"""
        )
        assertEquals(1, outcome!!.servers.size)
        assertEquals("NL", outcome.servers[0].name)
    }

    @Test
    fun parseServers_rejectsErrorAndMalformedPayloads() {
        assertNull(SubscriptionParsing.parseServers(null))
        assertNull(SubscriptionParsing.parseServers(""))
        assertNull(SubscriptionParsing.parseServers("   "))
        assertNull(SubscriptionParsing.parseServers("err"))
        assertNull(SubscriptionParsing.parseServers("not json"))
        assertNull(SubscriptionParsing.parseServers("42"))
        assertNull(SubscriptionParsing.parseServers("\"text\""))
        // Whole body without configs (e.g. expired subscription): failure,
        // not an empty list that would wipe the stored servers.
        assertNull(
            SubscriptionParsing.parseServers(
                """{"expire":"2020-01-01","size":"0","hash":""}"""
            )
        )
        assertNull(SubscriptionParsing.parseServers("""{"configs":"nope"}"""))
    }

    @Test
    fun parseServers_emptyConfigsIsEmptyOutcome() {
        val outcome = SubscriptionParsing.parseServers("""{"configs":[]}""")
        assertEquals(0, outcome!!.servers.size)
        val bare = SubscriptionParsing.parseServers("[]")
        assertEquals(0, bare!!.servers.size)
    }

    @Test
    fun parseServers_skipsBrokenEntriesAndFallsBackNames() {
        val outcome = SubscriptionParsing.parseServers(
            """
            [
              null,
              "junk",
              {"name":"No outbounds"},
              {"name":"Empty outbounds","outbounds":[]},
              {"name":null,"outbounds":[{"id":1}]},
              {"outbounds":[{"id":2}]},
              {"name":"   ","outbounds":[{"id":3}]},
              {"name":123,"outbounds":[{"id":4}]},
              {"name":"  🇹🇷   Turkey  ","outbounds":[{"id":5}]}
            ]
            """.trimIndent()
        )
        assertEquals(4, outcome!!.skippedEntries)
        assertEquals(
            listOf("Server 5", "Server 6", "Server 7", "123", "🇹🇷 Turkey"),
            outcome.servers.map { it.name },
        )
    }

    @Test
    fun parseServers_dedupesExactDuplicatesKeepsNamesakes() {
        val outcome = SubscriptionParsing.parseServers(
            """
            [
              {"name":"DE","outbounds":[{"id":1}]},
              {"name":"DE","outbounds":[{"id":1}]},
              {"name":"DE","outbounds":[{"id":2}]}
            ]
            """.trimIndent()
        )
        assertEquals(2, outcome!!.servers.size)
        assertEquals(1, outcome.duplicatesRemoved)
    }

    @Test
    fun parseServers_veryLongList() {
        val body = buildString {
            append('[')
            for (i in 1..2000) {
                if (i > 1) append(',')
                append("""{"name":"Server $i","outbounds":[{"id":$i}]}""")
            }
            append(']')
        }
        val outcome = SubscriptionParsing.parseServers(body)
        assertEquals(2000, outcome!!.servers.size)
        assertEquals("Server 2000", outcome.servers.last().name)
    }

    @Test
    fun selectionIndex_identityBeatsNamesake() {
        val servers = listOf(
            SubscriptionParsing.ParsedServer("DE", """[{"id":1}]"""),
            SubscriptionParsing.ParsedServer("DE", """[{"id":2}]"""),
            SubscriptionParsing.ParsedServer("NL", """[{"id":3}]"""),
        )
        // +1 for the Auto Connect row at position 0.
        assertEquals(
            2,
            SubscriptionParsing.selectionIndex(servers, "DE", """[{"id":2}]""", 1),
        )
        assertEquals(
            3,
            SubscriptionParsing.selectionIndex(servers, "NL", "changed", 1),
        )
        // Gone entirely: clamp previous position into range.
        assertEquals(
            3,
            SubscriptionParsing.selectionIndex(servers, "FR", "x", 99),
        )
        assertEquals(
            0,
            SubscriptionParsing.selectionIndex(emptyList(), "FR", "x", 5),
        )
    }

    @Test
    fun trafficUpdate_rejectsSentinelsAndBlanks() {
        assertNull(SubscriptionParsing.trafficUpdate("bad", "bad"))
        assertNull(SubscriptionParsing.trafficUpdate(null, null))
        assertNull(SubscriptionParsing.trafficUpdate("", "  "))
        assertNull(SubscriptionParsing.trafficUpdate("err", "bad"))
        assertEquals(
            "2027-01-01" to "12.5 GB / 100 GB",
            SubscriptionParsing.trafficUpdate(" 2027-01-01 ", "12.5 GB / 100 GB"),
        )
        // One usable field is enough (unlimited size, known expiry).
        assertEquals(
            "2027-01-01" to null,
            SubscriptionParsing.trafficUpdate("2027-01-01", ""),
        )
        assertEquals(
            null to "3 GB",
            SubscriptionParsing.trafficUpdate("bad", "3 GB"),
        )
    }

    @Test
    fun formatProto_normalAndDegenerateInputs() {
        assertEquals(
            "singbox+vless 1-42",
            SubscriptionParsing.formatProto("singbox", "vless", 1, 42, tileStyle = false),
        )
        assertEquals(
            "singbox+vless+42",
            SubscriptionParsing.formatProto("singbox", "vless", 1, 42, tileStyle = true),
        )
        assertEquals(
            "xray 0-7",
            SubscriptionParsing.formatProto("xray", "", 0, 7, tileStyle = false),
        )
        assertEquals(
            "",
            SubscriptionParsing.formatProto(null, null, 0, 7, tileStyle = false),
        )
        assertEquals(
            "7",
            SubscriptionParsing.formatProto("", " ", 0, 7, tileStyle = true),
        )
    }
}
