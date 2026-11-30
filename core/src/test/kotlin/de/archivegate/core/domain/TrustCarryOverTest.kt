package de.archivegate.core.domain

import de.archivegate.core.model.SourceId.MIRROR_LIST
import de.archivegate.core.model.SourceId.WIKIDATA
import de.archivegate.core.model.SourceId.WIKIPEDIA
import de.archivegate.core.model.Trust
import org.junit.Assert.assertEquals
import org.junit.Test

class TrustCarryOverTest {

    @Test
    fun `ausgefallene Quelle wird aus dem letzten Stand uebernommen`() {
        val m = TrustCarryOver.merge(setOf(WIKIDATA), Trust.UNCONFIRMED, setOf(WIKIDATA, WIKIPEDIA), failedNow = setOf(WIKIPEDIA))
        assertEquals(Trust.CONFIRMED, m.trust)
        assertEquals(setOf(WIKIPEDIA), m.carried)
    }

    @Test
    fun `erfolgreiche Quelle, die den Host nicht mehr nennt, zaehlt nicht`() {
        val m = TrustCarryOver.merge(setOf(WIKIDATA), Trust.UNCONFIRMED, setOf(WIKIDATA, WIKIPEDIA), failedNow = emptySet())
        assertEquals(Trust.UNCONFIRMED, m.trust)
    }

    @Test
    fun `Betrug bleibt Betrug`() {
        val m = TrustCarryOver.merge(emptySet(), Trust.FRAUDULENT, setOf(WIKIDATA, WIKIPEDIA, MIRROR_LIST), setOf(WIKIDATA, WIKIPEDIA))
        assertEquals(Trust.FRAUDULENT, m.trust)
    }

    @Test
    fun `nie bestaetigter Host wird nicht durch Ausfall bestaetigt`() {
        val m = TrustCarryOver.merge(setOf(MIRROR_LIST), Trust.UNCONFIRMED, emptySet(), setOf(WIKIDATA, WIKIPEDIA))
        assertEquals(Trust.UNCONFIRMED, m.trust)
    }
}
