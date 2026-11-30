package de.archivegate.core.block

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import javax.inject.Inject

/** Antwort eines Resolvers für einen Host. */
sealed interface DnsAnswer {
    data class Resolved(val addresses: List<InetAddress>) : DnsAnswer
    /** NXDOMAIN bzw. "Host unbekannt" – Java/OkHttp unterscheiden das nicht weiter. */
    data object NotFound : DnsAnswer
    data object Timeout : DnsAnswer
    data class Failed(val message: String) : DnsAnswer
}

/** Was beim HTTP-Abruf über den aktiven (sicheren) Pfad beobachtet wurde. */
data class HttpObservation(
    val redirectHosts: List<String> = emptyList(),
    val finalHost: String? = null,
    val bodySample: String? = null,
    val failure: HttpFailure? = null,
)

enum class HttpFailure { TIMEOUT, CONNECTION_REFUSED, CONNECTION_RESET, TLS, DNS, OTHER }

enum class DnsBlockKind {
    /** System-DNS kennt den Host nicht, DoH schon -> klassische Provider-DNS-Sperre. */
    NXDOMAIN,
    /** System-DNS antwortet mit 0.0.0.0, 127.x, privaten Netzen o. Ä. */
    SINKHOLE,
    /** System-DNS antwortet mit einer bekannten Sperrseiten-IP. */
    KNOWN_BLOCK_IP,
}

enum class PathBlockKind {
    /** Weiterleitung auf eine bekannte Sperrseite (z. B. CUII-Hinweis). */
    BLOCK_PAGE_REDIRECT,
    /** Seiteninhalt enthält Sperrhinweis-Merkmale. */
    BLOCK_PAGE_CONTENT,
    /** DNS ok, aber Verbindung bricht ab/läuft in Timeout -> IP-/SNI-Sperre möglich. */
    CONNECTION_FAILURE,
}

data class BlockAssessment(
    val dnsBlock: DnsBlockKind? = null,
    val pathBlock: PathBlockKind? = null,
    val evidence: String? = null,
) {
    /** Ist der Host über den aktuell genutzten Weg nicht nutzbar? Dann nächste Stufe probieren. */
    val blocksActivePath: Boolean get() = pathBlock != null

    /** DNS-Sperre erkannt, aber per DoH umgangen. */
    val dnsBlockBypassed: Boolean get() = dnsBlock != null && pathBlock == null

    /** Eindeutige Sperre (nicht bloß ein Verbindungsproblem). */
    val isDefiniteBlock: Boolean
        get() = pathBlock == PathBlockKind.BLOCK_PAGE_REDIRECT ||
            pathBlock == PathBlockKind.BLOCK_PAGE_CONTENT ||
            (dnsBlock != null && pathBlock != null)

    companion object {
        val NONE = BlockAssessment()
    }
}

/**
 * Konfigurierbare Merkmale bekannter Sperren. Die Standardwerte decken die
 * Hinweisseite der deutschen CUII ab; Sperr-IPs variieren je Provider und
 * werden deshalb nur über die Einstellungen ergänzt, nicht geraten.
 */
data class BlockSignatures(
    val blockPageHosts: Set<String> = setOf("notice.cuii.info", "cuii.info"),
    val blockPageMarkers: List<String> = listOf(
        "Clearingstelle Urheberrecht im Internet",
        "cuii.info",
        "Diese Webseite ist aufgrund einer Sperranordnung nicht verfügbar",
    ),
    val blockIps: Set<String> = emptySet(),
)

class BlockDetector @Inject constructor(
    private val signatures: BlockSignatures,
) {

    fun assess(system: DnsAnswer, secure: DnsAnswer, http: HttpObservation?): BlockAssessment {
        val dns = assessDns(system, secure)
        val path = http?.let { assessPath(secure, it) }
        return BlockAssessment(
            dnsBlock = dns?.first,
            pathBlock = path?.first,
            evidence = listOfNotNull(dns?.second, path?.second).joinToString("; ").ifEmpty { null },
        )
    }

    private fun assessDns(system: DnsAnswer, secure: DnsAnswer): Pair<DnsBlockKind, String>? {
        val secureAddrs = (secure as? DnsAnswer.Resolved)?.addresses.orEmpty()
        val securePublic = secureAddrs.any { !isSinkhole(it) }

        return when (system) {
            is DnsAnswer.NotFound ->
                if (securePublic) DnsBlockKind.NXDOMAIN to "System-DNS: Host unbekannt, DoH: ${secureAddrs.first().hostAddress}" else null

            is DnsAnswer.Resolved -> {
                val known = system.addresses.firstOrNull { it.hostAddress in signatures.blockIps }
                when {
                    known != null -> DnsBlockKind.KNOWN_BLOCK_IP to "System-DNS liefert Sperr-IP ${known.hostAddress}"
                    system.addresses.isNotEmpty() && system.addresses.all(::isSinkhole) && securePublic ->
                        DnsBlockKind.SINKHOLE to "System-DNS liefert ${system.addresses.first().hostAddress}"
                    // Abweichende öffentliche IPs allein sind KEIN Sperrbeweis (CDNs, GeoDNS).
                    else -> null
                }
            }

            else -> null
        }
    }

    private fun assessPath(secure: DnsAnswer, http: HttpObservation): Pair<PathBlockKind, String>? {
        val hosts = http.redirectHosts + listOfNotNull(http.finalHost)
        hosts.firstOrNull { h -> signatures.blockPageHosts.any { h == it || h.endsWith(".$it") } }?.let {
            return PathBlockKind.BLOCK_PAGE_REDIRECT to "Weiterleitung auf $it"
        }
        http.bodySample?.let { body ->
            signatures.blockPageMarkers.firstOrNull { body.contains(it, ignoreCase = true) }?.let {
                return PathBlockKind.BLOCK_PAGE_CONTENT to "Sperrhinweis im Inhalt: \"$it\""
            }
        }
        val resolvedOk = secure is DnsAnswer.Resolved && secure.addresses.isNotEmpty()
        val connectionProblem = http.failure in setOf(HttpFailure.TIMEOUT, HttpFailure.CONNECTION_RESET, HttpFailure.CONNECTION_REFUSED)
        if (resolvedOk && connectionProblem) {
            return PathBlockKind.CONNECTION_FAILURE to "Verbindung: ${http.failure}"
        }
        return null
    }

    companion object {
        fun isSinkhole(addr: InetAddress): Boolean =
            addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress ||
                (addr is Inet6Address && (addr.address[0].toInt() and 0xFE) == 0xFC) || // fc00::/7 ULA
                (addr is Inet4Address && addr.address[0].toInt() == 0) // 0.0.0.0/8
    }
}
