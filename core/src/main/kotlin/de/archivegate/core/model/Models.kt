package de.archivegate.core.model

/**
 * Herkunft eines Domain-Fundes. Jede Quelle zählt im Konsens höchstens einmal,
 * egal wie oft sie eine Domain nennt.
 */
enum class SourceId(val label: String) {
    /** Wikidata, Eigenschaft P856 ("offizielle Website"). */
    WIKIDATA("Wikidata"),

    /** Englische Wikipedia, explizit eingetragene URLs in der Infobox. */
    WIKIPEDIA("Wikipedia"),

    /** Offizielle Spiegelliste (FAQ #mirrors) auf einer bereits verifizierten Domain. */
    MIRROR_LIST("Spiegelliste"),

    /** Vom Nutzer hinterlegte .onion-Adresse (selbstauthentifizierend). */
    ONION_SEED("Onion-Seed"),
}

/** Ein einzelner Fund: Quelle X nennt Host Y. */
data class SourceHit(
    val host: String,
    val url: String,
    val source: SourceId,
    val detail: String = "",
)

/** Eine verifizierte Quelle (offizielle Spiegelliste) warnt explizit vor diesem Host. */
data class FraudReport(
    val host: String,
    val reportedBy: String,
)

enum class Trust {
    /** Mindestens zwei unabhängige Quellen nennen den Host. */
    CONFIRMED,

    /** Weniger als zwei unabhängige Quellen – möglicher Phishing-Mirror. */
    UNCONFIRMED,

    /** Von der offiziellen Spiegelliste als Betrug markiert. Überstimmt alles andere. */
    FRAUDULENT,
}

data class DomainCandidate(
    val host: String,
    val url: String,
    val trust: Trust,
    val sources: Set<SourceId>,
    val hits: List<SourceHit>,
    val fraudReport: FraudReport?,
) {
    val isOnion: Boolean get() = host.endsWith(".onion")
}

/** Status, wie er in der UI als Badge erscheint. */
enum class DomainStatus {
    ONLINE,
    SLOW,
    BLOCKED,
    OFFLINE,
    SUSPICIOUS,
    UNCONFIRMED,
    FRAUDULENT,
    TOR_ONLY,
    UNKNOWN,
}
