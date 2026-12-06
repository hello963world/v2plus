package com.hamkar.v2plus.ui

/**
 * Datacenter / brand detection for server rows: a small brand icon +
 * label under the config name (the set Hiddify ships in
 * assets/images/orgs, sourced here from Simple Icons, CC0).
 *
 * There is NO provider/logo data source in the subscription
 * payload: SubscriptionParsing keeps only each entry's `name` and
 * its raw `outbounds` JSON, and ServerConfig has no provider, icon
 * or logo field (name / outbounds / pingVal / proto only). The
 * only provider signals that exist in-app are therefore the ones
 * derived here:
 *
 * Detection is keyword-based over the server name first (explicit
 * provider tags panels put there), then over the raw outbound text
 * (hostnames such as `*.hetzner.com` or `*.cloudflare.com`), then
 * provider-owned hostname suffixes matched against the extracted
 * endpoint host ([endpointHost]). Unknown providers resolve to
 * null; the row then falls back to showing the endpoint host
 * itself as its datacenter line (see ConfigAdapter.bindBrand) —
 * panel-style names like "FI - Private" over opaque panel
 * hostnames match nothing, which is why no logos appeared on
 * device at all before that fallback existed.
 */
object BrandResolver {

    enum class Brand(val label: String, val iconSlug: String?) {
        CLOUDFLARE("Cloudflare", "cloudflare"),
        CLOUDFLARE_WARP("Cloudflare WARP", "cloudflare"),
        HETZNER("Hetzner", "hetzner"),
        OVH("OVH", "ovh"),
        DIGITALOCEAN("DigitalOcean", "digitalocean"),
        AWS("Amazon AWS", null), // no CC0 icon; generic server icon
        GOOGLE_CLOUD("Google Cloud", "googlecloud"),
        AZURE("Microsoft Azure", null),
        ORACLE("Oracle Cloud", null),
        VULTR("Vultr", "vultr"),
        LINODE("Linode", null),
        AKAMAI("Akamai", "akamai"),
        CONTABO("Contabo", "contabo"),
        SCALEWAY("Scaleway", "scaleway"),
        UPCLOUD("UpCloud", "upcloud"),
        ALIBABA("Alibaba Cloud", "alibabacloud"),
        TENCENT("Tencent Cloud", null),
        HOSTINGER("Hostinger", "hostinger"),
        GCORE("Gcore", "gcore"),
        FASTLY("Fastly", "fastly"),
        NETCUP("netcup", "netcup"),
        IONOS("IONOS", "ionos"),
        GODADDY("GoDaddy", "godaddy"),
        NAMECHEAP("Namecheap", "namecheap"),
        FLYIO("Fly.io", "flydotio"),
        VERCEL("Vercel", "vercel"),
        DATACAMP("DataCamp", "datacamp"),
        M247("M247", null),
        LEASEWEB("Leaseweb", null),
        ARVAN("ArvanCloud", null),
    }

    // Distinctive substrings (lowercase). Long/unique names match as
    // substrings; short ambiguous tokens use word boundaries below.
    private val substringRules: List<Pair<Brand, List<String>>> = listOf(
        Brand.CLOUDFLARE_WARP to listOf("warp"),
        Brand.CLOUDFLARE to listOf("cloudflare", "کلادفلر", "کلودفلر"),
        Brand.HETZNER to listOf("hetzner", "هتزنر"),
        Brand.DIGITALOCEAN to listOf("digitalocean", "digital ocean", "دیجیتال اوشن"),
        Brand.AWS to listOf("amazonaws", "amazon", "آمازون"),
        Brand.GOOGLE_CLOUD to listOf("googlecloud", "google cloud", "گوگل کلاد"),
        Brand.AZURE to listOf("azure", "microsoft", "مایکروسافت"),
        Brand.ORACLE to listOf("oracle", "اوراکل"),
        Brand.VULTR to listOf("vultr"),
        Brand.LINODE to listOf("linode"),
        Brand.AKAMAI to listOf("akamai"),
        Brand.CONTABO to listOf("contabo"),
        Brand.SCALEWAY to listOf("scaleway"),
        Brand.UPCLOUD to listOf("upcloud"),
        Brand.ALIBABA to listOf("alibaba", "aliyun", "علی بابا"),
        Brand.TENCENT to listOf("tencent"),
        Brand.HOSTINGER to listOf("hostinger"),
        Brand.GCORE to listOf("gcore", "g-core"),
        Brand.FASTLY to listOf("fastly"),
        Brand.NETCUP to listOf("netcup"),
        Brand.IONOS to listOf("ionos", "1&1"),
        Brand.GODADDY to listOf("godaddy", "go daddy"),
        Brand.NAMECHEAP to listOf("namecheap"),
        Brand.FLYIO to listOf("fly.io", "flyio"),
        Brand.VERCEL to listOf("vercel"),
        Brand.DATACAMP to listOf("datacamp"),
        Brand.LEASEWEB to listOf("leaseweb"),
        Brand.ARVAN to listOf("arvan", "آروان"),
    )

    // Short tokens: only as whole words / host labels, so e.g. "aws"
    // inside a random hostname hash does not false-positive.
    private val wordRules: List<Pair<Brand, Regex>> = listOf(
        Brand.OVH to Regex("""(?<![a-z0-9])ovh(?![a-z0-9])"""),
        Brand.AWS to Regex("""(?<![a-z0-9])aws(?![a-z0-9])"""),
        Brand.GOOGLE_CLOUD to Regex("""(?<![a-z0-9])gcp(?![a-z0-9])"""),
        Brand.ORACLE to Regex("""(?<![a-z0-9])oci(?![a-z0-9])"""),
        Brand.M247 to Regex("""(?<![a-z0-9])m247(?![a-z0-9])"""),
    )

    // Provider-owned hostname suffixes that contain none of the
    // keywords above: Hetzner's robot hosts (your-server.de),
    // Azure's cloudapp domains, Google's user-content domain and
    // Scaleway's legacy online.net. Matched against the extracted
    // endpoint host only, on a dot boundary, so lookalike domains
    // ("notyour-server.de", "your-server.de.evil.com") never hit.
    private val hostSuffixRules: List<Pair<Brand, List<String>>> = listOf(
        Brand.HETZNER to listOf("your-server.de"),
        Brand.AZURE to listOf("cloudapp.net", "cloudapp.azure.com"),
        Brand.GOOGLE_CLOUD to listOf("googleusercontent.com"),
        Brand.SCALEWAY to listOf("online.net"),
    )

    private val addressRegex = Regex("\"address\"\\s*:\\s*\"([^\"]+)\"")
    private val serverRegex = Regex("\"server\"\\s*:\\s*\"([^\"]+)\"")

    fun resolve(name: String, outbounds: String = ""): Brand? =
        resolveIn(name.lowercase()) ?: resolveIn(outbounds.lowercase())
            ?: resolveHost(endpointHost(outbounds))

    private fun resolveHost(host: String?): Brand? {
        if (host == null) return null
        for ((brand, suffixes) in hostSuffixRules) {
            if (suffixes.any { host == it || host.endsWith(".$it") }) return brand
        }
        return null
    }

    /**
     * The endpoint host of the first outbound in the raw JSON
     * (xray `address`, sing-box `server`), lowercased, without
     * scheme, port or path — or null when no usable endpoint
     * exists. For entries whose provider cannot be identified
     * this host is the only datacenter identity the payload
     * offers, and the row shows it as its datacenter line.
     */
    fun endpointHost(outbounds: String): String? {
        if (outbounds.isBlank()) return null
        val raw = addressRegex.find(outbounds)?.groupValues?.get(1)
            ?: serverRegex.find(outbounds)?.groupValues?.get(1)
            ?: return null
        var host = raw.trim().lowercase()
        if ("://" in host) host = host.substringAfter("://")
        host = host.substringBefore('/').substringBefore('?').substringBefore('#')
        host = if (host.startsWith("[")) {
            // Bracketed IPv6: keep through the closing bracket,
            // drop any :port after it.
            val end = host.indexOf(']')
            if (end >= 0) host.substring(0, end + 1) else return null
        } else {
            host.substringBefore(':')
        }
        if (host.isBlank()) return null
        // Must look like a host/IP, not a fragment of something else.
        if (!host.all { it.isLetterOrDigit() || it in ".-[]:" }) return null
        return host
    }

    private fun resolveIn(text: String): Brand? {
        if (text.isBlank()) return null
        for ((brand, keywords) in substringRules) {
            if (keywords.any { it in text }) return brand
        }
        for ((brand, regex) in wordRules) {
            if (regex.containsMatchIn(text)) return brand
        }
        return null
    }
}
