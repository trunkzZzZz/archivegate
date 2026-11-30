package de.archivegate.core.source

import de.archivegate.core.Fixtures
import de.archivegate.core.model.SourceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WikidataParserTest {

    @Test
    fun `liest aktive P856-Werte und ignoriert veraltete`() {
        val result = WikidataParser.parse(Fixtures.read("wikidata_p856.json"))
        assertEquals("Q115288326", result.entityId)
        assertEquals(listOf("annas-archive.example", "annas-archive.mirror-b.example"), result.hits.map { it.host })
        assertTrue(result.hits.all { it.source == SourceId.WIKIDATA })
        assertTrue(result.hits.first().detail.contains("preferred"))
        assertEquals(2, result.skipped.size) // Enddatum + deprecated
    }

    @Test
    fun `fehlendes Item liefert keine Treffer`() {
        val result = WikidataParser.parse("""{"entities":{"-1":{"site":"enwiki","missing":""}}}""")
        assertTrue(result.hits.isEmpty())
    }
}

class WikipediaInfoboxParserTest {

    private val infobox = listOf(
        "{{Infobox website",
        "| name           = Anna's Archive",
        "| website        = {{plainlist |",
        "* {{URL | https://annas-archive.example/}}<ref name=\"a\">{{cite web |title=X |url=https://news.example/article |website=News}}</ref>",
        "* {{URL | https://mirror-b.example/}}<ref name=\"a\" />",
        "* {{URL | mirror-c.example}}",
        "}}",
        "| commercial     = No",
        "| url_note       = irrelevant https://other-param.example",
        "}}",
        "'''Anna's Archive''' is ... <ref>{{cite web |url=https://body-ref.example/}}</ref>",
    ).joinToString("\n")

    @Test
    fun `liest URLs aus der Infobox und ignoriert Einzelnachweise`() {
        val result = WikipediaInfoboxParser.parse(infobox)
        assertEquals(listOf("annas-archive.example", "mirror-b.example", "mirror-c.example"), result.hits.map { it.host })
        assertFalse(result.derivedFromWikidata)
    }

    @Test
    fun `Official-URL-Vorlage ohne Argument gilt als aus Wikidata abgeleitet`() {
        val result = WikipediaInfoboxParser.parse("{{Infobox website\n| name = X\n| website = {{Official URL}}\n}}")
        assertTrue(result.hits.isEmpty())
        assertTrue(result.derivedFromWikidata)
    }

    @Test
    fun `fehlender website-Parameter gilt als aus Wikidata abgeleitet`() {
        val result = WikipediaInfoboxParser.parse("{{Infobox website\n| name = X\n}}")
        assertTrue(result.derivedFromWikidata)
    }

    @Test
    fun `extrahiert Wikitext aus der API-Antwort`() {
        val json = """{"parse":{"title":"X","pageid":1,"wikitext":"{{Infobox website\n| website = {{URL|a.example}}\n}}"}}"""
        val wikitext = WikipediaInfoboxParser.extractWikitext(json)!!
        assertEquals("a.example", WikipediaInfoboxParser.parse(wikitext).hits.single().host)
    }
}

class MirrorListParserTest {

    private val result = MirrorListParser.parse(Fixtures.read("faq_mirrors.html"), "https://annas-archive.example")

    @Test
    fun `liest offizielle Spiegel`() {
        assertTrue(result.sectionFound)
        assertEquals(listOf("annas-archive.example", "mirror-b.example", "mirror-c.example"), result.official)
    }

    @Test
    fun `erkennt Betrugsdomains`() {
        assertEquals(listOf("annas-archive.fake-one.example", "fake-two.example"), result.fraudulent)
    }

    @Test
    fun `nicht empfohlene Spiegel sind weder offiziell noch Betrug`() {
        assertEquals(listOf("forked.example"), result.notRecommended)
        assertFalse("forked.example" in result.official)
    }

    @Test
    fun `liest nichts ausserhalb des Abschnitts`() {
        val all = result.official + result.fraudulent + result.notRecommended
        assertFalse("unrelated.example" in all)
        assertFalse("after-section.example" in all)
    }

    @Test
    fun `fehlender Abschnitt wird gemeldet`() {
        assertFalse(MirrorListParser.parse("<html><body><h3 id='faq'>x</h3></body></html>").sectionFound)
    }

    @Test
    fun `wandelt in Treffer und Betrugsmeldungen um`() {
        val hits = MirrorListParser.toHits(result, "annas-archive.example")
        assertTrue(hits.all { it.source == SourceId.MIRROR_LIST })
        assertEquals("annas-archive.example", MirrorListParser.toFraudReports(result, "annas-archive.example").first().reportedBy)
    }
}
