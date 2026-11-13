package com.example.pathfinder_vpn.tunnel.packet

/**
 * Well-known public DNS-over-HTTPS servers, blocked by name (subdomains included) when
 * [com.example.pathfinder_vpn.core.model.FilterPolicy.blockDoh] is on. Apps that use DoH resolve
 * these names with ordinary DNS first; a blocked answer makes browsers fall back to the system
 * resolver, which the filter sees. Only names that serve DNS alone, never a provider's website.
 */
internal object DohServers {
    val NAMES = listOf(
        // Google
        "dns.google", "dns.google.com",
        // Cloudflare (1.1.1.1, families, Chrome's and Firefox's endpoints, Zero Trust gateways)
        "cloudflare-dns.com", "one.one.one.one", "cloudflare-gateway.com",
        // Quad9
        "dns.quad9.net", "dns9.quad9.net", "dns10.quad9.net", "dns11.quad9.net", "dns12.quad9.net",
        // Cisco OpenDNS
        "doh.opendns.com", "doh.familyshield.opendns.com", "doh.sandbox.opendns.com",
        // AdGuard (public, family, unfiltered, private ids under d.)
        "dns.adguard-dns.com", "family.adguard-dns.com", "unfiltered.adguard-dns.com", "d.adguard-dns.com",
        "dns.adguard.com", "dns-family.adguard.com", "dns-unfiltered.adguard.com",
        // NextDNS, Control D
        "dns.nextdns.io", "dns1.nextdns.io", "dns2.nextdns.io", "dns.controld.com", "freedns.controld.com",
        // Mullvad
        "dns.mullvad.net", "doh.mullvad.net",
        // CleanBrowsing, DNS.SB, Comcast, LibreDNS, Applied Privacy, SWITCH, Digitale Gesellschaft
        "doh.cleanbrowsing.org", "doh.dns.sb", "doh.sb", "doh.xfinity.com", "doh.libredns.gr",
        "doh.applied-privacy.net", "dns.switch.ch", "dns.digitale-gesellschaft.ch",
        // AliDNS, DNSPod, 360
        "dns.alidns.com", "doh.pub", "dns.pub", "doh.360.cn",
        // Wikimedia, Njalla, FFMUC
        "wikimedia-dns.org", "dns.njal.la", "doh.ffmuc.net",
    )

    /**
     * Firefox's canary domain: an NXDOMAIN answer tells Firefox the network filters DNS, and its
     * automatic DoH stays off (https://support.mozilla.org/kb/canary-domain-use-application-dnsnet).
     */
    const val FIREFOX_CANARY = "use-application-dns.net"
}
