package com.hamkar.v2plus.ui

/**
 * Datacenter / brand detection for server rows: a small brand icon +
 * label under the config name (the set Hiddify ships in
 * assets/images/orgs, sourced here from Simple Icons, CC0).
 *
 * Detection is keyword-based over the server name first (explicit
 * provider tags panels put there), then over the raw outbound text
 * (hostnames such as `*.hetzner.com` or `*.cloudflare.com`).
 * Unknown providers resolve to null and the row shows no subtitle.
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

    fun resolve(name: String, outbounds: String = ""): Brand? =
        resolveIn(name.lowercase()) ?: resolveIn(outbounds.lowercase())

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
