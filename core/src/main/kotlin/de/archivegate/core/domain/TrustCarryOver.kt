package de.archivegate.core.domain

import de.archivegate.core.model.SourceId
import de.archivegate.core.model.Trust

/**
 * Fällt eine Quelle vorübergehend aus (Timeout, 5xx), soll das nicht alle Domains
 * auf "unbestätigt" zurückstufen. Übernommen werden nur Bestätigungen genau der
 * Quellen, die dieses Mal fehlgeschlagen sind – eine Quelle, die erfolgreich
 * geantwortet und den Host NICHT mehr genannt hat, zählt nicht mehr.
 */
object TrustCarryOver {

    data class Merged(val sources: Set<SourceId>, val trust: Trust, val carried: Set<SourceId>)

    fun merge(
        current: Set<SourceId>,
        currentTrust: Trust,
        previous: Set<SourceId>,
        failedNow: Set<SourceId>,
        minIndependentSources: Int = DomainConsensus.MIN_INDEPENDENT_SOURCES,
    ): Merged {
        if (currentTrust == Trust.FRAUDULENT) return Merged(current, Trust.FRAUDULENT, emptySet())
        val carried = (previous intersect failedNow) - current
        val merged = current + carried
        val trust = if (merged.size >= minIndependentSources) Trust.CONFIRMED else Trust.UNCONFIRMED
        return Merged(merged, trust, carried)
    }
}
