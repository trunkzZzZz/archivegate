package de.archivegate.core.probe

import org.jsoup.Jsoup
import javax.inject.Inject

data class FingerprintResult(
    val score: Int,
    val matched: List<String>,
    val parkingSignals: List<String>,
) {
    val looksGenuine: Boolean get() = score >= SiteFingerprint.MIN_SCORE && parkingSignals.isEmpty()
}

/**
 * Prüft charakteristische Merkmale der echten Seite, um Parking- und
 * Platzhalterseiten zu erkennen. Ein exakter Klon würde den Fingerprint
 * bestehen – dagegen schützt die Zwei-Quellen-Regel, nicht dieser Check.
 */
class SiteFingerprint @Inject constructor() {

    fun evaluate(html: String?): FingerprintResult {
        if (html.isNullOrBlank()) return FingerprintResult(0, emptyList(), listOf("leere Antwort"))
        val doc = Jsoup.parse(html)
        val title = normalizeQuotes(doc.title())
        val description = doc.selectFirst("meta[name=description]")?.attr("content").orEmpty()
        val text = doc.body()?.text().orEmpty()
        val lowerText = text.lowercase()

        val matched = buildList {
            if (title.contains("Anna's Archive", ignoreCase = true)) add("Titel")
            if (description.contains("open-data library", ignoreCase = true) ||
                description.contains("Sci-Hub", ignoreCase = true)
            ) add("Meta-Beschreibung")
            if (doc.select("form[action*=/search], a[href*=/search]").isNotEmpty()) add("Suche")
            if (doc.select("a[href*=/faq]").isNotEmpty() && doc.select("a[href*=/donate]").isNotEmpty()) add("FAQ/Spenden-Links")
            if (lowerText.contains("shadow librar") || lowerText.contains("library genesis") || lowerText.contains("z-library")) add("Inhalt")
        }

        val parking = buildList {
            PARKING_MARKERS.filter { m -> Regex("""\b${Regex.escape(m)}\b""").containsMatchIn(lowerText) }
                .forEach { add("Parking: \"$it\"") }
            if (text.length < 200) add("kaum Inhalt (${text.length} Zeichen)")
        }
        return FingerprintResult(matched.size, matched, parking)
    }

    private fun normalizeQuotes(s: String) = s.replace('’', '\'').replace('‘', '\'')

    companion object {
        const val MIN_SCORE = 3
        private val PARKING_MARKERS = listOf(
            "this domain is for sale",
            "buy this domain",
            "domain is parked",
            "parked free",
            "domain parking",
            "diese domain steht zum verkauf",
            "domain kaufen",
            "sedo",
            "afternic",
            "dan.com",
            "this domain has been seized",
            "domain seized",
        )
    }
}
