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
    fun labelsAndIcons() {
        assertEquals("Hetzner", BrandResolver.Brand.HETZNER.label)
        assertEquals("hetzner", BrandResolver.Brand.HETZNER.iconSlug)
        // Brands without a CC0 icon fall back to the generic server icon.
        assertNull(BrandResolver.Brand.AWS.iconSlug)
        assertNull(BrandResolver.Brand.AZURE.iconSlug)
    }
}
