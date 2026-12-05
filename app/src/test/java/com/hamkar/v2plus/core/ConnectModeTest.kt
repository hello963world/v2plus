package com.hamkar.v2plus.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectModeTest {

    @Test
    fun knownCoreValues() {
        assertEquals(ConnectMode.SINGBOX, ConnectModeResolver.resolve("singbox", "{}"))
        assertEquals(ConnectMode.XRAY, ConnectModeResolver.resolve("xray", "{}"))
        assertEquals(ConnectMode.WIREGUARD, ConnectModeResolver.resolve("wireguard", "{}"))
    }

    @Test
    fun aliasesAndCase() {
        assertEquals(ConnectMode.SINGBOX, ConnectModeResolver.resolve(" Sing-Box ", "{}"))
        assertEquals(ConnectMode.XRAY, ConnectModeResolver.resolve("XRAY", "{}"))
        assertEquals(ConnectMode.WIREGUARD, ConnectModeResolver.resolve("warp", "{}"))
        assertEquals(ConnectMode.WIREGUARD, ConnectModeResolver.resolve("wg", "{}"))
    }

    @Test
    fun blankCoreInfersDialect() {
        // Device-log case: core/proto blank for real servers.
        assertEquals(
            ConnectMode.XRAY,
            ConnectModeResolver.resolve("", """{"protocol":"vless","tag":"proxy-xray"}"""),
        )
        assertEquals(
            ConnectMode.SINGBOX,
            ConnectModeResolver.resolve(null, """{"type":"vless","tag":"proxy-singbox"}"""),
        )
        assertEquals(
            ConnectMode.WIREGUARD,
            ConnectModeResolver.resolve("", """{"type":"wireguard","private_key":"x"}"""),
        )
        // xray WireGuard has both keys; secretKey wins.
        assertEquals(
            ConnectMode.WIREGUARD,
            ConnectModeResolver.resolve(
                "unknown",
                """{"protocol":"wireguard","settings":{"secretKey":"x"}}""",
            ),
        )
    }

    @Test
    fun protocolWireguardWithoutSecretKey() {
        assertEquals(
            ConnectMode.WIREGUARD,
            ConnectModeResolver.resolve("", """{"protocol":"wireguard","settings":{}}"""),
        )
        // Tag value mentioning wireguard must not false-positive.
        assertEquals(
            ConnectMode.XRAY,
            ConnectModeResolver.resolve("", """{"protocol":"vless","tag":"wireguard"}"""),
        )
    }

    @Test
    fun blankEverythingDefaultsSingbox() {
        assertEquals(ConnectMode.SINGBOX, ConnectModeResolver.resolve("", ""))
        assertEquals(ConnectMode.SINGBOX, ConnectModeResolver.resolve(null, null))
    }
}
