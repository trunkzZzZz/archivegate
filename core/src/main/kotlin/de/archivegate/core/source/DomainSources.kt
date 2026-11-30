package de.archivegate.core.source

import de.archivegate.core.domain.HostNormalizer
import de.archivegate.core.model.FraudReport
import de.archivegate.core.model.SourceHit
import de.archivegate.core.model.SourceId
import de.archivegate.core.net.getText
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import javax.inject.Inject

/** Ergebnis einer Quellenabfrage. Fehler werden gemeldet, nicht geworfen. */
data class SourceResult(
    val source: SourceId,
    val hits: List<SourceHit> = emptyList(),
    val fraudReports: List<FraudReport> = emptyList(),
    val note: String? = null,
    val error: String? = null,
)

/**
 * Feste Startpunkte sind nur der Wikipedia-Artikeltitel und die API-Basen –
 * Domains selbst stehen nirgends im Code.
 */
data class SourceEndpoints(
    val wikidataApi: String = "https://www.wikidata.org/w/api.php",
    val wikipediaApi: String = "https://en.wikipedia.org/w/api.php",
    val articleTitle: String = "Anna's_Archive",
    val mirrorListPath: String = "/faq",
)

class DomainSources @Inject constructor(
    private val endpoints: SourceEndpoints,
) {

    suspend fun wikidata(client: OkHttpClient): SourceResult = guarded(SourceId.WIKIDATA) {
        // Item über den enwiki-Sitelink auflösen -> keine hart kodierte Q-ID nötig.
        val url = endpoints.wikidataApi.toHttpUrl().newBuilder()
            .addQueryParameter("action", "wbgetentities")
            .addQueryParameter("sites", "enwiki")
            .addQueryParameter("titles", endpoints.articleTitle)
            .addQueryParameter("props", "claims")
            .addQueryParameter("format", "json")
            .build()
        val parsed = WikidataParser.parse(client.getText(url.toString()))
        val note = buildString {
            append(parsed.entityId ?: "kein Item gefunden")
            if (parsed.skipped.isNotEmpty()) append(", ignoriert: ${parsed.skipped.size} veraltete")
        }
        SourceResult(SourceId.WIKIDATA, parsed.hits, note = note)
    }

    suspend fun wikipedia(client: OkHttpClient): SourceResult = guarded(SourceId.WIKIPEDIA) {
        val url = endpoints.wikipediaApi.toHttpUrl().newBuilder()
            .addQueryParameter("action", "parse")
            .addQueryParameter("page", endpoints.articleTitle)
            .addQueryParameter("prop", "wikitext")
            .addQueryParameter("section", "0")
            .addQueryParameter("format", "json")
            .addQueryParameter("formatversion", "2")
            .build()
        val wikitext = WikipediaInfoboxParser.extractWikitext(client.getText(url.toString()))
            ?: error("Artikel ohne Wikitext")
        val parsed = WikipediaInfoboxParser.parse(wikitext)
        SourceResult(
            SourceId.WIKIPEDIA,
            parsed.hits,
            note = when {
                parsed.derivedFromWikidata -> "Infobox übernimmt Wikidata – nicht unabhängig, ignoriert"
                parsed.hits.isEmpty() -> "keine URL in der Infobox"
                else -> "Infobox: ${parsed.hits.size} URL(s)"
            },
        )
    }

    /** Nur auf Hosts aufrufen, die bereits CONFIRMED sind und den Fingerprint bestehen. */
    suspend fun mirrorList(client: OkHttpClient, verifiedHost: String): SourceResult =
        guarded(SourceId.MIRROR_LIST) {
            val base = HostNormalizer.canonicalUrl(verifiedHost).trimEnd('/')
            val html = client.getText(base + endpoints.mirrorListPath, headers = mapOf("Accept-Language" to "en"))
            val parsed = MirrorListParser.parse(html, base)
            if (!parsed.sectionFound) error("Abschnitt #mirrors nicht gefunden")
            SourceResult(
                SourceId.MIRROR_LIST,
                hits = MirrorListParser.toHits(parsed, verifiedHost),
                fraudReports = MirrorListParser.toFraudReports(parsed, verifiedHost),
                note = "von $verifiedHost: ${parsed.official.size} offiziell, ${parsed.fraudulent.size} Betrug",
            )
        }

    private inline fun guarded(source: SourceId, block: () -> SourceResult): SourceResult =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SourceResult(source, error = e.message ?: e::class.simpleName)
        }
}
