package de.archivegate.core.probe

import de.archivegate.core.model.DomainStatus
import de.archivegate.core.model.Trust

/**
 * Leitet das UI-Badge ab. Vertrauen geht vor Erreichbarkeit: Eine unbestätigte
 * Domain bleibt "unbestätigt", auch wenn sie schnell antwortet.
 */
object StatusClassifier {

    const val SLOW_THRESHOLD_MS = 3_000L

    fun classify(
        trust: Trust,
        isOnion: Boolean,
        probe: ProbeResult?,
        slowThresholdMs: Long = SLOW_THRESHOLD_MS,
    ): DomainStatus = when {
        trust == Trust.FRAUDULENT -> DomainStatus.FRAUDULENT
        trust == Trust.UNCONFIRMED -> DomainStatus.UNCONFIRMED
        isOnion && probe == null -> DomainStatus.TOR_ONLY
        probe == null -> DomainStatus.UNKNOWN
        probe.block.isDefiniteBlock -> DomainStatus.BLOCKED
        // Reiner Verbindungsabbruch ohne Sperrbeweis -> "offline"; die Stufen-Logik
        // (Modul 3) wertet blocksActivePath trotzdem als Anlass für einen Fallback.
        probe.tlsValid == false -> DomainStatus.SUSPICIOUS
        probe.failure != null -> DomainStatus.OFFLINE
        probe.httpCode == null || probe.httpCode >= 500 -> DomainStatus.OFFLINE
        probe.fingerprint?.looksGenuine != true -> DomainStatus.SUSPICIOUS
        (probe.latencyMs ?: 0) > slowThresholdMs -> DomainStatus.SLOW
        else -> DomainStatus.ONLINE
    }
}
