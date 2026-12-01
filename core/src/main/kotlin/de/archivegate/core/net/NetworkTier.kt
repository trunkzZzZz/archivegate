package de.archivegate.core.net

import de.archivegate.core.block.BlockAssessment

/** Netzwerkstufen in Eskalationsreihenfolge. */
enum class NetworkTier(val label: String, val anonymizing: Boolean) {
    DOH("DNS-over-HTTPS", false),
    TOR("Tor", true),
    WIREGUARD("WireGuard", true),
}

/** Wie ein Seitenaufruf gescheitert ist – abgeleitet aus Geckos WebRequestError oder dem Prober. */
enum class FailureKind {
    DNS_NOT_FOUND,
    TIMEOUT,
    CONNECTION_RESET,
    CONNECTION_REFUSED,
    BLOCK_PAGE,
    /** Der Anonymisierungs-Proxy (Tor) ist nicht erreichbar. */
    PROXY,
    TLS,
    OTHER,
}

sealed interface FallbackDecision {
    val reason: String

    data class Stay(override val reason: String) : FallbackDecision
    data class SwitchTo(val tier: NetworkTier, override val reason: String) : FallbackDecision
    /** Keine weitere Stufe verfügbar. Bei anonymisierenden Stufen bleibt der Kill-Switch aktiv. */
    data class GiveUp(override val reason: String) : FallbackDecision
}

/**
 * Entscheidet über den automatischen Stufenwechsel. Grundsätze:
 *  - Es wird nur nach OBEN eskaliert (DoH -> Tor -> WireGuard), nie zurück auf eine
 *    weniger schützende Stufe – das wäre ein stilles Deanonymisieren.
 *  - TLS-Fehler lösen keinen Wechsel aus: Ein ungültiges Zertifikat kann Manipulation
 *    bedeuten und soll sichtbar bleiben, nicht "wegeskaliert" werden.
 *  - Jede Stufe wird pro Vorfall höchstens einmal versucht (keine Wechselschleifen).
 */
object TierFallbackPolicy {

    fun decide(
        current: NetworkTier,
        failure: FailureKind,
        available: Set<NetworkTier>,
        alreadyTried: Set<NetworkTier> = emptySet(),
        autoFallback: Boolean = true,
        assessment: BlockAssessment? = null,
    ): FallbackDecision {
        if (failure == FailureKind.TLS) return FallbackDecision.Stay("Zertifikatsfehler – kein automatischer Wechsel")
        if (failure == FailureKind.OTHER) return FallbackDecision.Stay("kein Hinweis auf eine Sperre")
        if (!looksLikeBlock(current, failure, assessment)) return FallbackDecision.Stay("Server antwortet, keine Sperre erkannt")
        if (!autoFallback) return FallbackDecision.Stay("automatischer Wechsel ist ausgeschaltet")

        val next = NetworkTier.entries
            .filter { it.ordinal > current.ordinal && it in available && it !in alreadyTried + current }
            .firstOrNull()
        return when {
            next != null -> FallbackDecision.SwitchTo(next, describe(failure))
            current.anonymizing -> FallbackDecision.GiveUp("${current.label} nicht nutzbar – Kill-Switch bleibt aktiv")
            else -> FallbackDecision.GiveUp("keine weitere Stufe eingerichtet")
        }
    }

    private fun looksLikeBlock(current: NetworkTier, failure: FailureKind, assessment: BlockAssessment?): Boolean = when (failure) {
        FailureKind.BLOCK_PAGE, FailureKind.PROXY -> true
        FailureKind.DNS_NOT_FOUND -> true
        // Bei DoH nur mit Beleg: Ein langsamer oder kurz gestörter Server (Timeout, Reset, Ablehnung)
        // ist meist keine Sperre. Ein Wechsel zu Tor brächte dann nur DDoS-Guard-Captchas
        // (Gerätetest). Auf Tor/WireGuard bleibt jeder Verbindungsfehler ein Ausfallsignal.
        FailureKind.TIMEOUT, FailureKind.CONNECTION_RESET, FailureKind.CONNECTION_REFUSED ->
            current != NetworkTier.DOH ||
                (assessment != null && (assessment.blocksActivePath || assessment.dnsBlock != null))
        else -> false
    }

    private fun describe(failure: FailureKind) = when (failure) {
        FailureKind.DNS_NOT_FOUND -> "Domain lässt sich nicht auflösen"
        FailureKind.TIMEOUT -> "Zeitüberschreitung"
        FailureKind.CONNECTION_RESET -> "Verbindung wurde zurückgesetzt"
        FailureKind.CONNECTION_REFUSED -> "Verbindung abgelehnt"
        FailureKind.BLOCK_PAGE -> "Sperrseite erkannt"
        FailureKind.PROXY -> "Anonymisierung ausgefallen"
        else -> "Fehler"
    }
}
