package de.archivegate.core.net

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * Wählbare DoH-Resolver. Die Bootstrap-IPs sorgen dafür, dass schon die Auflösung
 * des Resolvers selbst nicht über den (evtl. manipulierten) System-DNS läuft.
 */
enum class DohResolver(val label: String, val url: String, val bootstrap: List<String>) {
    CLOUDFLARE("Cloudflare", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111")),
    QUAD9("Quad9", "https://dns.quad9.net/dns-query", listOf("9.9.9.9", "149.112.112.112", "2620:fe::fe")),
    MULLVAD("Mullvad DNS", "https://dns.mullvad.net/dns-query", listOf("194.242.2.2", "2a07:e340::2")),
    CUSTOM("Eigene URL", "", emptyList()),
}

/** Die vom Prober benötigten Netzwerkpfade für die aktuell aktive Stufe. */
interface NetworkClients {
    /** Client über den aktiven Pfad (Stufe 1: DoH-Auflösung). */
    val http: OkHttpClient
    /** Unveränderter Provider-DNS – nur zur Sperrerkennung, nie zum Verbinden. */
    val systemDns: Dns
    /** Der DNS-Pfad, den [http] nutzt. */
    val secureDns: Dns

    /**
     * false bei Tor: Namen löst der Exit-Knoten auf. Lokale DNS-Abfragen wären dann nicht
     * nur bedeutungslos, sondern ein Leak am Tunnel vorbei – der Prober lässt sie weg.
     */
    val resolvesLocally: Boolean get() = true
}

object DohClientFactory {

    fun baseClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun dns(resolver: DohResolver, customUrl: String?, base: OkHttpClient): Dns {
        val url = if (resolver == DohResolver.CUSTOM) {
            requireNotNull(customUrl?.takeIf { it.isNotBlank() }) { "Eigene DoH-URL fehlt" }
        } else resolver.url
        return DnsOverHttps.Builder()
            .client(base)
            .url(url.toHttpUrl())
            .includeIPv6(true)
            .apply {
                if (resolver.bootstrap.isNotEmpty()) {
                    bootstrapDnsHosts(resolver.bootstrap.map { InetAddress.getByName(it) })
                }
            }
            .build()
    }

    fun clients(resolver: DohResolver, customUrl: String?, userAgent: String): NetworkClients {
        val base = baseClient()
        val doh = dns(resolver, customUrl, base)
        val http = base.newBuilder().dns(doh).addInterceptor(UserAgentInterceptor(userAgent)).build()
        return object : NetworkClients {
            override val http = http
            override val systemDns = Dns.SYSTEM
            override val secureDns = doh
        }
    }
}
