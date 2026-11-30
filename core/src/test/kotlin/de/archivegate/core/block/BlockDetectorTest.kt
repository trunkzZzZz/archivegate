package de.archivegate.core.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class BlockDetectorTest {

    private val detector = BlockDetector(BlockSignatures(blockIps = setOf("203.0.113.66")))

    private fun ips(vararg a: String) = DnsAnswer.Resolved(a.map { InetAddress.getByName(it) })
    private val publicIp = ips("198.51.100.10")

    @Test
    fun `NXDOMAIN beim Provider, Aufloesung per DoH ist eine DNS-Sperre`() {
        val r = detector.assess(DnsAnswer.NotFound, publicIp, HttpObservation(finalHost = "a.example"))
        assertEquals(DnsBlockKind.NXDOMAIN, r.dnsBlock)
        assertTrue(r.dnsBlockBypassed)
        assertFalse(r.blocksActivePath)
    }

    @Test
    fun `beide Resolver kennen den Host nicht - keine Sperre, Domain ist tot`() {
        val r = detector.assess(DnsAnswer.NotFound, DnsAnswer.NotFound, null)
        assertNull(r.dnsBlock)
        assertNull(r.pathBlock)
    }

    @Test
    fun `Sinkhole-Antworten werden erkannt`() {
        for (sink in listOf("0.0.0.0", "127.0.0.1", "10.1.2.3", "192.168.1.1", "::1")) {
            val r = detector.assess(ips(sink), publicIp, null)
            assertEquals("für $sink", DnsBlockKind.SINKHOLE, r.dnsBlock)
        }
    }

    @Test
    fun `konfigurierte Sperr-IP wird erkannt`() {
        val r = detector.assess(ips("203.0.113.66"), publicIp, null)
        assertEquals(DnsBlockKind.KNOWN_BLOCK_IP, r.dnsBlock)
    }

    @Test
    fun `abweichende oeffentliche IPs allein sind keine Sperre (CDN)`() {
        val r = detector.assess(ips("198.51.100.99"), publicIp, null)
        assertNull(r.dnsBlock)
    }

    @Test
    fun `Weiterleitung auf CUII-Hinweisseite ist eine eindeutige Sperre`() {
        val r = detector.assess(
            publicIp, publicIp,
            HttpObservation(redirectHosts = listOf("a.example"), finalHost = "notice.cuii.info"),
        )
        assertEquals(PathBlockKind.BLOCK_PAGE_REDIRECT, r.pathBlock)
        assertTrue(r.isDefiniteBlock)
        assertTrue(r.blocksActivePath)
    }

    @Test
    fun `Sperrhinweis im Seiteninhalt wird erkannt`() {
        val r = detector.assess(
            publicIp, publicIp,
            HttpObservation(finalHost = "a.example", bodySample = "<p>Clearingstelle Urheberrecht im Internet (CUII)</p>"),
        )
        assertEquals(PathBlockKind.BLOCK_PAGE_CONTENT, r.pathBlock)
    }

    @Test
    fun `Timeout trotz erfolgreicher DoH-Aufloesung deutet auf IP-Sperre`() {
        val r = detector.assess(publicIp, publicIp, HttpObservation(failure = HttpFailure.TIMEOUT))
        assertEquals(PathBlockKind.CONNECTION_FAILURE, r.pathBlock)
        assertTrue(r.blocksActivePath)
        assertFalse("Timeout allein ist kein Beweis", r.isDefiniteBlock)
    }

    @Test
    fun `DNS-Sperre plus Verbindungsabbruch ist eindeutig`() {
        val r = detector.assess(DnsAnswer.NotFound, publicIp, HttpObservation(failure = HttpFailure.CONNECTION_RESET))
        assertTrue(r.isDefiniteBlock)
    }

    @Test
    fun `TLS-Fehler ist keine Sperre`() {
        val r = detector.assess(publicIp, publicIp, HttpObservation(failure = HttpFailure.TLS))
        assertNull(r.pathBlock)
    }

    @Test
    fun `normale Seite ohne Auffaelligkeiten`() {
        val r = detector.assess(publicIp, publicIp, HttpObservation(finalHost = "a.example", bodySample = "<title>ok</title>"))
        assertEquals(BlockAssessment.NONE, r)
    }
}
