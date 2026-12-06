package com.hamkar.v2plus.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrandResolverTest {

    @Test
    fun nameKeywords() {
        assertEquals(BrandResolver.Brand.HETZNER, BrandResolver.resolve("🇩🇪 DE Hetzner 1"))
        assertEquals(BrandResolver.Brand.CLOUDFLARE, BrandResolver.resolve("Cloudflare CDN"))
        assertEquals(BrandResolver.Brand.CLOUDFLARE_WARP, BrandResolver.resolve("WARP free"))
        assertEquals(BrandResolver.Brand.OVH, BrandResolver.resolve("FR OVH-2"))
        assertEquals(BrandResolver.Brand.DIGITALOCEAN, BrandResolver.resolve("DigitalOcean SGP"))
        assertEquals(BrandResolver.Brand.AWS, BrandResolver.resolve("AWS Tokyo"))
        assertEquals(BrandResolver.Brand.AZURE, BrandResolver.resolve("Azure NL"))
        assertEquals(BrandResolver.Brand.ARVAN, BrandResolver.resolve("آروان تهران"))
        assertEquals(BrandResolver.Brand.HETZNER, BrandResolver.resolve("هتزنر آلمان"))
    }

    @Test
    fun outboundHostnameFallback() {
        assertEquals(
            BrandResolver.Brand.HETZNER,
            BrandResolver.resolve("🇫🇮 FI - Private", """{"server":"fi1.hetzner.com"}"""),
        )
        assertEquals(
            BrandResolver.Brand.CLOUDFLARE,
            BrandResolver.resolve("CDN node", """{"host":"x.cloudflare.com"}"""),
        )
        assertEquals(
            BrandResolver.Brand.AWS,
            BrandResolver.resolve("US node", """{"server":"ec2-1-2-3-4.compute.amazonaws.com"}"""),
        )
    }

    @Test
    fun nameWinsOverOutbound() {
        assertEquals(
            BrandResolver.Brand.OVH,
            BrandResolver.resolve("OVH FR", """{"server":"x.hetzner.com"}"""),
        )
    }

    @Test
    fun unknownAndFalsePositives() {
        assertNull(BrandResolver.resolve("🇫🇮 FI - Private 2"))
        assertNull(BrandResolver.resolve(""))
        // Short tokens must be whole words, not substrings of hashes.
        assertNull(BrandResolver.resolve("node", """{"id":"xawsx9ovhzz"}"""))
        assertNull(BrandResolver.resolve("M2477 special"))
    }

    @Test
    fun hostSuffixProviders() {
        // Provider-owned host suffixes that contain no keyword:
        // Hetzner robot hosts, Azure cloudapp, Google user-content,
        // Scaleway's legacy online.net.
        assertEquals(
            BrandResolver.Brand.HETZNER,
            BrandResolver.resolve("🇫🇮 FI - Private", """{"address":"static.1.2.3.4.clients.your-server.de"}"""),
        )
        assertEquals(
            BrandResolver.Brand.AZURE,
            BrandResolver.resolve("NL node", """{"server":"vm1.westeurope.cloudapp.azure.com"}"""),
        )
        assertEquals(
            BrandResolver.Brand.AZURE,
            BrandResolver.resolve("NL node", """{"server":"vm1.cloudapp.net"}"""),
        )
        assertEquals(
            BrandResolver.Brand.GOOGLE_CLOUD,
            BrandResolver.resolve("US node", """{"server":"a.googleusercontent.com"}"""),
        )
        assertEquals(
            BrandResolver.Brand.SCALEWAY,
            BrandResolver.resolve("FR node", """{"server":"x.online.net"}"""),
        )
        // Lookalike domains must not hit the suffix rules.
        assertNull(BrandResolver.resolve("node", """{"server":"notyour-server.de"}"""))
        assertNull(BrandResolver.resolve("node", """{"server":"your-server.de.evil.com"}"""))
    }

    @Test
    fun endpointHostExtraction() {
        assertEquals(
            "fi2.example-panel.com",
            BrandResolver.endpointHost(
                """[{"address":"fi2.example-panel.com","outbound":{"settings":{"vnext":[{"address":"fi2.example-panel.com","port":443}]}}}]""",
            ),
        )
        assertEquals(
            "de1.example.com",
            BrandResolver.endpointHost("""{"type":"vmess","server":"de1.example.com:8443"}"""),
        )
        assertEquals(
            "203.0.113.10",
            BrandResolver.endpointHost("""{"address":"203.0.113.10:443"}"""),
        )
        assertEquals(
            "a.example.com",
            BrandResolver.endpointHost("""{"address":"https://a.example.com:443/path"}"""),
        )
        assertNull(BrandResolver.endpointHost("{}"))
        assertNull(BrandResolver.endpointHost(""))
        assertNull(BrandResolver.endpointHost("""{"id":"abc"}"""))
    }

    @Test
    fun panelShapeWithoutProviderSignal() {
        // The device subscription's shape: panel-style names over
        // opaque panel hostnames. No provider can be identified —
        // resolve() stays null (the row then falls back to the
        // endpoint host as its datacenter line).
        val outbounds = """[{"address":"se1.panel-example.net","core":"xray",""" +
            """"outbound":{"protocol":"vmess","settings":{"vnext":[{"address":"se1.panel-example.net","port":443}]}}}]"""
        assertNull(BrandResolver.resolve("🇸🇪 SE - Private", outbounds))
        assertEquals("se1.panel-example.net", BrandResolver.endpointHost(outbounds))
    }

    @Test
    fun labelsAndIcons() {
        assertEquals("Hetzner", BrandResolver.Brand.HETZNER.label)
        assertEquals("hetzner", BrandResolver.Brand.HETZNER.iconSlug)
        // Brands without a CC0 icon fall back to the generic server icon.
        assertNull(BrandResolver.Brand.AWS.iconSlug)
        assertNull(BrandResolver.Brand.AZURE.iconSlug)
    }
}
