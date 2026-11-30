package de.archivegate.core.domain

import de.archivegate.core.model.DomainCandidate
import de.archivegate.core.model.FraudReport
import de.archivegate.core.model.SourceHit
import de.archivegate.core.model.SourceId
import de.archivegate.core.model.Trust
import javax.inject.Inject

/**
 * Konsens-Regel des Domain-Finders:
 *  - Ein Host ist CONFIRMED, wenn mindestens [minIndependentSources] verschiedene Quellen ihn nennen.
 *  - Mehrfachnennungen derselben Quelle zählen einmal.
 *  - Ein Betrugshinweis der offiziellen Spiegelliste überstimmt jede Bestätigung.
 *
 * Bewusst zustandslos und ohne I/O, damit die Regel isoliert testbar ist.
 */
class DomainConsensus @Inject constructor() {

    fun evaluate(
        hits: List<SourceHit>,
        fraudReports: List<FraudReport> = emptyList(),
        minIndependentSources: Int = MIN_INDEPENDENT_SOURCES,
    ): List<DomainCandidate> {
        val fraudByHost = fraudReports
            .mapNotNull { r -> HostNormalizer.normalize(r.host)?.let { it to r.copy(host = it) } }
            .toMap()

        val normalizedHits = hits.mapNotNull { hit ->
            HostNormalizer.normalize(hit.host)?.let { hit.copy(host = it) }
        }

        val hosts = (normalizedHits.map { it.host } + fraudByHost.keys).distinct()

        return hosts.map { host ->
            val hostHits = normalizedHits.filter { it.host == host }
            val sources: Set<SourceId> = hostHits.mapTo(linkedSetOf()) { it.source }
            val fraud = fraudByHost[host]
            val trust = when {
                fraud != null -> Trust.FRAUDULENT
                sources.size >= minIndependentSources -> Trust.CONFIRMED
                else -> Trust.UNCONFIRMED
            }
            DomainCandidate(
                host = host,
                url = HostNormalizer.canonicalUrl(host),
                trust = trust,
                sources = sources,
                hits = hostHits,
                fraudReport = fraud,
            )
        }.sortedWith(compareBy({ it.trust.ordinal }, { -it.sources.size }, { it.host }))
    }

    companion object {
        const val MIN_INDEPENDENT_SOURCES = 2
    }
}
