package com.hamkar.v2plus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsValidationTest {

    @Test
    fun validProxyAddressesNormalize() {
        assertEquals("0.0.0.0:20800", SettingsValidation.normalizeProxyAddr("0.0.0.0:20800"))
        assertEquals("127.0.0.1:1080", SettingsValidation.normalizeProxyAddr(" 127.0.0.1:01080 "))
        assertEquals("localhost:20800", SettingsValidation.normalizeProxyAddr("LOCALHOST:20800"))
        assertEquals("192.168.1.5:65535", SettingsValidation.normalizeProxyAddr("192.168.1.5:65535"))
        assertEquals("my-host.local:1", SettingsValidation.normalizeProxyAddr("my-host.local:1"))
    }

    @Test
    fun invalidProxyAddressesRejected() {
        for (bad in listOf(
            null, "", "   ", "abc", "0.0.0.0", "0.0.0.0:", ":20800",
            "0.0.0.0:0", "0.0.0.0:65536", "0.0.0.0:99999", "0.0.0.0:-1",
            "0.0.0.0:20a00", "256.0.0.1:20800", "1.2.3:20800",
            "1.2.3.4.5:20800", "socks5://127.0.0.1:20800",
            "127.0.0.1:20800/path", "127.0.0.1 :20800",
            "[::1]:20800", "::1:20800", "-bad-:20800", ".bad:20800",
            "bad..host:20800", "host:port:extra",
        )) {
            assertNull("expected null for <$bad>", SettingsValidation.normalizeProxyAddr(bad))
        }
    }

    @Test
    fun dnsModeSanitized() {
        assertEquals(0, SettingsValidation.sanitizeDnsMode(0))
        assertEquals(1, SettingsValidation.sanitizeDnsMode(1))
        assertEquals(2, SettingsValidation.sanitizeDnsMode(2))
        assertEquals(0, SettingsValidation.sanitizeDnsMode(3))
        assertEquals(0, SettingsValidation.sanitizeDnsMode(-1))
        assertEquals("Google (8.8.8.8)", SettingsValidation.dnsModeLabel(1))
        assertEquals("ISP / system", SettingsValidation.dnsModeLabel(99))
    }
}
