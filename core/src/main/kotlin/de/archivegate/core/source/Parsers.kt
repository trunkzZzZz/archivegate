package de.archivegate.core.source

import de.archivegate.core.domain.HostNormalizer
import de.archivegate.core.model.FraudReport
import de.archivegate.core.model.SourceHit
import de.archivegate.core.model.SourceId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/**
 * Parst die Antwort von `wbgetentities` und liefert alle gültigen P856-Werte.
 * Ignoriert werden: Rang "deprecated" und Aussagen mit Enddatum (Qualifier P582),
 * denn genau so markiert Wikidata aufgegebene oder beschlagnahmte Domains.
 */
object WikidataParser {

    data class Result(val entityId: String?, val hits: List<SourceHit>, val skipped: List<String>)

    fun parse(json: String): Result {
        val root = Json.parseToJsonElement(json).jsonObject
        val entities = root["entities"]?.jsonObject ?: return Result(null, emptyList(), emptyList())
        val (entityId, entity) = entities.entries.firstOrNull { (id, _) -> id.startsWith("Q") }
            ?: return Result(null, emptyList(), emptyList())
        val claims = (entity as JsonObject)["claims"]?.jsonObject?.get("P856") as? JsonArray
            ?: return Result(entityId, emptyList(), emptyList())

        val hits = mutableListOf<SourceHit>()
        val skipped = mutableListOf<String>()
        for (claim in claims) {
            val obj = claim.jsonObject
            val rank = obj["rank"]?.jsonPrimitive?.content ?: "normal"
            val value = obj["mainsnak"]?.jsonObject
                ?.get("datavalue")?.jsonObject
                ?.get("value")?.jsonPrimitive?.content ?: continue
            val ended = obj["qualifiers"]?.jsonObject?.containsKey("P582") == true
            if (rank == "deprecated" || ended) {
                skipped += value
                continue
            }
            val host = HostNormalizer.normalize(value) ?: continue
            hits += SourceHit(host, value, SourceId.WIKIDATA, "$entityId P856 ($rank)")
        }
        return Result(entityId, hits, skipped)
    }
}

/**
 * Liest die `website`/`url`-Parameter der Infobox aus dem Wikitext.
 *
 * Wichtig: Steht dort {{Official URL}} o. Ä. ohne eigene URL, holt die Vorlage den Wert
 * aus Wikidata – dann ist Wikipedia KEINE unabhängige Quelle und liefert keine Treffer.
 */
object WikipediaInfoboxParser {

    data class Result(val hits: List<SourceHit>, val derivedFromWikidata: Boolean)

    private val paramStart = Regex("""^\s*\|\s*(website|url)\s*=(.*)$""", RegexOption.IGNORE_CASE)
    private val nextParam = Regex("""^\s*\|\s*[\w ]+\s*=""")
    private val refTags = Regex("""<ref[^>]*/>|<ref[^>]*>.*?</ref>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val urlTemplate = Regex("""\{\{\s*URL\s*\|\s*([^|}]+)""", RegexOption.IGNORE_CASE)
    private val officialTemplate = Regex("""\{\{\s*Official (?:URL|website)\s*(\|\s*([^|}]*))?""", RegexOption.IGNORE_CASE)
    private val bareUrl = Regex("""https?://[^\s|\]}<]+""")
    private val wikidataPull = Regex("""\{\{\s*(wikidata|#property|#statements)\b""", RegexOption.IGNORE_CASE)

    /** Holt `parse.wikitext` aus einer MediaWiki-API-Antwort (formatversion=2). */
    fun extractWikitext(apiJson: String): String? =
        (Json.parseToJsonElement(apiJson).jsonObject["parse"] as? JsonObject)
            ?.get("wikitext")?.jsonPrimitive?.content

    fun parse(wikitext: String): Result {
        val value = extractParamValues(wikitext)
        // {{Infobox website}} ohne website-Parameter zieht P856 automatisch aus Wikidata.
        if (value.isBlank()) return Result(emptyList(), derivedFromWikidata = true)

        val cleaned = refTags.replace(value, " ")
        val urls = linkedSetOf<String>()
        urlTemplate.findAll(cleaned).forEach { urls += it.groupValues[1].trim() }
        var officialWithoutArg = false
        officialTemplate.findAll(cleaned).forEach { m ->
            val arg = m.groupValues[2].trim()
            if (arg.isEmpty()) officialWithoutArg = true else urls += arg
        }
        bareUrl.findAll(cleaned).forEach { urls += it.value }

        val hits = urls.mapNotNull { url ->
            HostNormalizer.normalize(url)?.let { SourceHit(it, url, SourceId.WIKIPEDIA, "Infobox") }
        }.distinctBy { it.host }

        val derived = hits.isEmpty() && (officialWithoutArg || wikidataPull.containsMatchIn(cleaned))
        return Result(hits, derivedFromWikidata = derived)
    }

    /** Sammelt den Wert eines Parameters über mehrere Zeilen (z. B. {{plainlist}}). */
    private fun extractParamValues(wikitext: String): String {
        val out = StringBuilder()
        var collecting = false
        for (line in wikitext.lineSequence()) {
            val start = paramStart.find(line)
            when {
                start != null -> {
                    collecting = true
                    out.append(start.groupValues[2]).append('\n')
                }
                collecting && (nextParam.containsMatchIn(line) || line.trim() == "}}") -> collecting = false
                collecting -> out.append(line).append('\n')
            }
        }
        return out.toString()
    }
}

/**
 * Parst den FAQ-Abschnitt `#mirrors`. Der Abschnitt besteht aus Absätzen mit
 * `<br>`-getrennten Zeilen; Überschriften in `<strong>` wechseln die Kategorie
 * ("Not recommended", "Fraudulent"). Zeilen mit "DO NOT USE" sind immer Betrug.
 */
object MirrorListParser {

    enum class Category { OFFICIAL, NOT_RECOMMENDED, FRAUDULENT }

    data class Result(
        val official: List<String>,
        val notRecommended: List<String>,
        val fraudulent: List<String>,
        val sectionFound: Boolean,
    )

    private val domainInText = Regex("""\b((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,24})\b""", RegexOption.IGNORE_CASE)

    fun parse(html: String, baseUrl: String = ""): Result {
        val doc = Jsoup.parse(html, baseUrl)
        val heading = doc.getElementById("mirrors") ?: return Result(emptyList(), emptyList(), emptyList(), false)

        val buckets = Category.entries.associateWith { linkedSetOf<String>() }
        var sibling: Element? = heading.nextElementSibling()
        while (sibling != null && sibling.tagName() !in setOf("h1", "h2", "h3")) {
            parseBlock(sibling, buckets)
            sibling = sibling.nextElementSibling()
        }
        return Result(
            official = buckets.getValue(Category.OFFICIAL).toList(),
            notRecommended = buckets.getValue(Category.NOT_RECOMMENDED).toList(),
            fraudulent = buckets.getValue(Category.FRAUDULENT).toList(),
            sectionFound = true,
        )
    }

    private fun parseBlock(block: Element, buckets: Map<Category, MutableSet<String>>) {
        var category = Category.OFFICIAL
        val line = StringBuilder()
        val lineLinks = mutableListOf<String>()

        fun flushLine() {
            val text = line.toString()
            if (text.isNotBlank() || lineLinks.isNotEmpty()) {
                val effective = if (text.contains("DO NOT USE", ignoreCase = true)) Category.FRAUDULENT else category
                val hosts = buildList {
                    lineLinks.mapNotNullTo(this) { HostNormalizer.normalize(it) }
                    // Betrugs-/Warnzeilen enthalten bewusst keine Links -> Host aus dem Text lesen.
                    if (effective != Category.OFFICIAL || lineLinks.isEmpty()) {
                        domainInText.findAll(text).firstOrNull()?.let { m ->
                            HostNormalizer.normalize(m.value)?.let { add(it) }
                        }
                    }
                }
                buckets.getValue(effective).addAll(hosts)
            }
            line.clear()
            lineLinks.clear()
        }

        for (node in block.childNodes()) {
            when {
                node is Element && node.tagName() == "br" -> flushLine()
                node is Element && node.tagName() in setOf("strong", "b") -> {
                    flushLine()
                    val t = node.text().lowercase()
                    category = when {
                        "fraud" in t || "scam" in t -> Category.FRAUDULENT
                        "not recommended" in t -> Category.NOT_RECOMMENDED
                        else -> category
                    }
                }
                node is Element && node.tagName() == "a" -> {
                    lineLinks += node.absUrl("href").ifEmpty { node.attr("href") }
                    line.append(node.text())
                }
                node is Element -> line.append(node.text())
                node is TextNode -> line.append(node.text())
            }
        }
        flushLine()
    }

    fun toFraudReports(result: Result, reportedBy: String): List<FraudReport> =
        result.fraudulent.map { FraudReport(it, reportedBy) }

    fun toHits(result: Result, sourceHost: String): List<SourceHit> =
        result.official.map { host ->
            SourceHit(host, HostNormalizer.canonicalUrl(host), SourceId.MIRROR_LIST, "FAQ auf $sourceHost")
        }
}
