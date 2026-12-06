package com.hamkar.v2plus.ui

import com.hamkar.v2plus.types.ServerConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * ServerEndpointInfo: the home Selected card's destination data.
 * The DNS seam is always substituted here — no test performs a
 * real lookup.
 */
class ServerEndpointInfoTest {

    private lateinit var originalResolver: ServerEndpointInfo.HostResolver

    @Before
    fun saveResolver() {
        originalResolver = ServerEndpointInfo.hostResolver
    }

    @After
    fun restoreResolver() {
        ServerEndpointInfo.hostResolver = originalResolver
    }

    private fun noDns(): ServerEndpointInfo.HostResolver =
        ServerEndpointInfo.HostResolver { host ->
            throw AssertionError("resolver must not be called for literal endpoint $host")
        }

    @Test
    fun ipv4LiteralPassesThroughWithoutDns() {
        ServerEndpointInfo.hostResolver = noDns()
        val config = ServerConfig("DE", """[{"address":"203.0.113.7","port":443}]""")
        assertEquals("203.0.113.7", ServerEndpointInfo.destinationIp(config))
    }

    @Test
    fun bracketedIpv6LiteralPassesThroughUnbracketed() {
        ServerEndpointInfo.hostResolver = noDns()
        val config = ServerConfig("DE", """[{"address":"[2001:db8::10]","port":443}]""")
        assertEquals("2001:db8::10", ServerEndpointInfo.destinationIp(config))
    }

    @Test
    fun hostnameResolvesThroughTheInjectedSeam() {
        var seenHost: String? = null
        ServerEndpointInfo.hostResolver = ServerEndpointInfo.HostResolver { host ->
            seenHost = host
            "198.51.100.23"
        }
        val config = ServerConfig("DE", """[{"address":"de1.your-server.de","port":443}]""")
        assertEquals("198.51.100.23", ServerEndpointInfo.destinationIp(config))
        assertEquals("de1.your-server.de", seenHost)
    }

    @Test
    fun resolutionFailureYieldsNullNotAFabricatedAddress() {
        ServerEndpointInfo.hostResolver = ServerEndpointInfo.HostResolver { null }
        val config = ServerConfig("DE", """[{"address":"gone.example.org","port":443}]""")
        assertNull(ServerEndpointInfo.destinationIp(config))
    }

    @Test
    fun configWithoutEndpointYieldsNull() {
        ServerEndpointInfo.hostResolver = noDns()
        assertNull(ServerEndpointInfo.destinationIp(ServerConfig("Empty", "{}")))
        assertNull(ServerEndpointInfo.destinationIp(ServerConfig("Blank", "")))
    }

    @Test
    fun ipLiteralRecognition() {
        assertTrue(ServerEndpointInfo.isIpLiteral("1.2.3.4"))
        assertTrue(ServerEndpointInfo.isIpLiteral("255.255.255.255"))
        assertTrue(ServerEndpointInfo.isIpLiteral("2001:db8::1"))
        assertTrue(ServerEndpointInfo.isIpLiteral("[2001:db8::1]"))
        assertFalse(ServerEndpointInfo.isIpLiteral("256.1.1.1"))
        assertFalse(ServerEndpointInfo.isIpLiteral("1.2.3"))
        assertFalse(ServerEndpointInfo.isIpLiteral("1.2.3.4.5"))
        assertFalse(ServerEndpointInfo.isIpLiteral("de1.your-server.de"))
        assertFalse(ServerEndpointInfo.isIpLiteral(""))
    }

    @Test
    fun brandAndHostDelegateToBrandResolver() {
        val branded = ServerConfig(
            "🇩🇪 DE - Hetzner",
            """[{"address":"de1.your-server.de","port":443}]""",
        )
        assertEquals(BrandResolver.Brand.HETZNER, ServerEndpointInfo.brandOf(branded))
        assertEquals("de1.your-server.de", ServerEndpointInfo.hostOf(branded))

        val anonymous = ServerConfig("Mystery", """[{"address":"node42.example.org"}]""")
        assertNull(ServerEndpointInfo.brandOf(anonymous))
        assertEquals("node42.example.org", ServerEndpointInfo.hostOf(anonymous))
    }
}
