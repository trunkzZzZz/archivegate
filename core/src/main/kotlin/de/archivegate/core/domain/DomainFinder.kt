package de.archivegate.core.domain

import de.archivegate.core.model.DomainCandidate
import de.archivegate.core.model.DomainStatus
import de.archivegate.core.model.SourceHit
import de.archivegate.core.model.SourceId
import de.archivegate.core.model.Trust
import de.archivegate.core.net.NetworkClients
import de.archivegate.core.probe.DomainProber
import de.archivegate.core.probe.ProbeResult
import de.archivegate.core.probe.StatusClassifier
import de.archivegate.core.source.DomainSources
import de.archivegate.core.source.SourceResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject

data class FoundDomain(
    val candidate: DomainCandidate,
    val probe: ProbeResult?,
    val status: DomainStatus,
)

data class FinderReport(
    val domains: List<FoundDomain>,
    val sources: List<SourceResult>,
) {
    val allSourcesFailed: Boolean get() = sources.none { it.error == null }
}

/**
 * Zweiphasiger Ablauf:
 *  Phase 1: Wikidata + Wikipedia (+ Onion-Seed) -> Konsens -> bestätigte Domains prüfen.
 *  Phase 2: Spiegelliste von der ersten bestätigten, erreichbaren, echten Domain laden
 *           -> neuer Konsens inkl. Betrugsliste -> restliche Domains prüfen.
 * Die Spiegelliste einer unbestätigten Domain wird nie gelesen – sonst könnte sich
 * ein Phishing-Mirror selbst "bestätigen".
 */
class DomainFinder @Inject constructor(
    private val sources: DomainSources,
    private val consensus: DomainConsensus,
    private val prober: DomainProber,
) {

    suspend fun run(clients: NetworkClients, onionSeeds: List<String> = emptyList()): FinderReport = coroutineScope {
        val wikidata = async { sources.wikidata(clients.http) }
        val wikipedia = async { sources.wikipedia(clients.http) }
        val baseResults = listOf(wikidata.await(), wikipedia.await())
        val seedHits = onionSeeds.mapNotNull { raw ->
            HostNormalizer.normalize(raw)?.takeIf { it.endsWith(".onion") }
                ?.let { SourceHit(it, HostNormalizer.canonicalUrl(it), SourceId.ONION_SEED, "Einstellungen") }
        }

        val probes = mutableMapOf<String, ProbeResult>()
        val phase1 = consensus.evaluate(baseResults.flatMap { it.hits } + seedHits)
        probeAll(phase1.filter { it.trust == Trust.CONFIRMED && probeable(it, clients) }.map { it.host }, clients, probes)

        val mirrorResult = fetchMirrorList(phase1, probes, clients)
        val allResults = baseResults + listOfNotNull(mirrorResult)
        val phase2 = consensus.evaluate(
            allResults.flatMap { it.hits } + seedHits,
            mirrorResult?.fraudReports.orEmpty(),
        )
        probeAll(
            phase2.filter { it.trust != Trust.FRAUDULENT && probeable(it, clients) && it.host !in probes }.map { it.host },
            clients, probes,
        )

        FinderReport(
            domains = phase2.map { c ->
                val probe = probes[c.host]
                FoundDomain(c, probe, StatusClassifier.classify(c.trust, c.isOnion, probe))
            },
            sources = allResults,
        )
    }

    private suspend fun fetchMirrorList(
        phase1: List<DomainCandidate>,
        probes: Map<String, ProbeResult>,
        clients: NetworkClients,
    ): SourceResult? {
        val verified = phase1
            .filter { it.trust == Trust.CONFIRMED }
            .mapNotNull { c -> probes[c.host]?.let { c to it } }
            .filter { (c, p) -> StatusClassifier.classify(c.trust, c.isOnion, p) in USABLE }
            .sortedBy { (_, p) -> p.latencyMs ?: Long.MAX_VALUE }
            .map { it.first.host }
        if (verified.isEmpty()) {
            return SourceResult(SourceId.MIRROR_LIST, error = "keine bestätigte, erreichbare Domain für die Spiegelliste")
        }
        var last: SourceResult? = null
        for (host in verified) {
            val result = sources.mirrorList(clients.http, host)
            if (result.error == null) return result
            last = result
        }
        return last
    }

    private suspend fun probeAll(hosts: List<String>, clients: NetworkClients, into: MutableMap<String, ProbeResult>) =
        coroutineScope {
            val gate = Semaphore(PARALLEL_PROBES)
            hosts.distinct().map { host ->
                async { gate.withPermit { host to prober.probe(host, clients) } }
            }.awaitAll().toMap(into)
        }

    /** .onion ist nur über Tor erreichbar (erkennbar daran, dass nicht lokal aufgelöst wird). */
    private fun probeable(c: DomainCandidate, clients: NetworkClients) = !c.isOnion || !clients.resolvesLocally

    companion object {
        private const val PARALLEL_PROBES = 4
        private val USABLE = setOf(DomainStatus.ONLINE, DomainStatus.SLOW)
    }
}
