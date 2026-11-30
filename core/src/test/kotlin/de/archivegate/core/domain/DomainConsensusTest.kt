package de.archivegate.core.domain

import de.archivegate.core.model.FraudReport
import de.archivegate.core.model.SourceHit
import de.archivegate.core.model.SourceId
import de.archivegate.core.model.Trust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainConsensusTest {

    private val consensus = DomainConsensus()
    private fun hit(host: String, source: SourceId) = SourceHit(host, "https://$host/", source)

    @Test
    fun `zwei unabhaengige Quellen bestaetigen eine Domain`() {
        val result = consensus.evaluate(listOf(hit("a.example", SourceId.WIKIDATA), hit("a.example", SourceId.WIKIPEDIA)))
        assertEquals(Trust.CONFIRMED, result.single().trust)
        assertEquals(setOf(SourceId.WIKIDATA, SourceId.WIKIPEDIA), result.single().sources)
    }

    @Test
    fun `eine einzelne Quelle reicht nicht`() {
        val result = consensus.evaluate(listOf(hit("a.example", SourceId.WIKIDATA)))
        assertEquals(Trust.UNCONFIRMED, result.single().trust)
    }

    @Test
    fun `Mehrfachnennung derselben Quelle zaehlt nur einmal`() {
        val result = consensus.evaluate(
            listOf(
                hit("a.example", SourceId.MIRROR_LIST),
                hit("a.example", SourceId.MIRROR_LIST),
                SourceHit("a.example", "https://a.example/other", SourceId.MIRROR_LIST),
            ),
        )
        assertEquals(Trust.UNCONFIRMED, result.single().trust)
        assertEquals(1, result.single().sources.size)
    }

    @Test
    fun `Schreibweisen werden zusammengefuehrt`() {
        val result = consensus.evaluate(
            listOf(
                SourceHit("https://WWW.A.Example/", "https://WWW.A.Example/", SourceId.WIKIDATA),
                SourceHit("a.example.", "a.example.", SourceId.WIKIPEDIA),
            ),
        )
        assertEquals("a.example", result.single().host)
        assertEquals(Trust.CONFIRMED, result.single().trust)
    }

    @Test
    fun `Homoglyph-Domain verschmilzt nicht mit der echten Domain`() {
        // kyrillisches "а" (U+0430) statt lateinischem "a"
        val result = consensus.evaluate(
            listOf(hit("annas-archive.example", SourceId.WIKIDATA), hit("аnnas-archive.example", SourceId.WIKIPEDIA)),
        )
        assertEquals(2, result.size)
        assertTrue(result.all { it.trust == Trust.UNCONFIRMED })
        assertTrue(result.any { it.host.startsWith("xn--") })
    }

    @Test
    fun `Betrugsmeldung ueberstimmt Bestaetigung`() {
        val result = consensus.evaluate(
            listOf(hit("evil.example", SourceId.WIKIDATA), hit("evil.example", SourceId.WIKIPEDIA)),
            listOf(FraudReport("evil.example", "a.example")),
        )
        assertEquals(Trust.FRAUDULENT, result.single().trust)
    }

    @Test
    fun `nur gemeldete Betrugsdomain erscheint trotzdem in der Liste`() {
        val result = consensus.evaluate(emptyList(), listOf(FraudReport("fake.example", "a.example")))
        assertEquals(Trust.FRAUDULENT, result.single().trust)
        assertTrue(result.single().sources.isEmpty())
    }

    @Test
    fun `IP-Literale und Muell werden verworfen`() {
        val result = consensus.evaluate(
            listOf(hit("192.0.2.1", SourceId.WIKIDATA), hit("localhost", SourceId.WIKIDATA), hit("   ", SourceId.WIKIPEDIA)),
        )
        assertTrue(result.isEmpty())
    }

    @Test
    fun `bestaetigte Domains stehen vorn`() {
        val result = consensus.evaluate(
            listOf(
                hit("z.example", SourceId.WIKIDATA),
                hit("b.example", SourceId.WIKIDATA), hit("b.example", SourceId.WIKIPEDIA),
            ),
        )
        assertEquals(listOf("b.example", "z.example"), result.map { it.host })
    }

    @Test
    fun `Onion-Adressen werden erkannt und ohne TLS kanonisiert`() {
        val onion = "a".repeat(56) + ".onion"
        val c = consensus.evaluate(listOf(hit(onion, SourceId.ONION_SEED))).single()
        assertTrue(c.isOnion)
        assertEquals("http://$onion/", c.url)
        assertNull(c.fraudReport)
    }
}
