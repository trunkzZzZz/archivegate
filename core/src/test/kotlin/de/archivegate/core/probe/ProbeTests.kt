package de.archivegate.core.probe

import de.archivegate.core.Fixtures
import de.archivegate.core.block.BlockAssessment
import de.archivegate.core.block.BlockDetector
import de.archivegate.core.block.BlockSignatures
import de.archivegate.core.block.DnsBlockKind
import de.archivegate.core.block.HttpFailure
import de.archivegate.core.block.PathBlockKind
import de.archivegate.core.model.DomainStatus
import de.archivegate.core.model.Trust
import de.archivegate.core.net.NetworkClients
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class SiteFingerprintTest {

    private val fp = SiteFingerprint()

    @Test
    fun `echte Startseite besteht`() {
        val r = fp.evaluate(Fixtures.read("genuine_home.html"))
        assertTrue(r.matched.toString(), r.looksGenuine)
        assertTrue("Titel" in r.matched) // trotz typografischem Apostroph
    }

    @Test
    fun `Parking-Seite faellt durch`() {
        val r = fp.evaluate(Fixtures.read("parked.html"))
        assertFalse(r.looksGenuine)
        assertTrue(r.parkingSignals.isNotEmpty())
    }

    @Test
    fun `leere Antwort faellt durch`() {
        assertFalse(fp.evaluate("").looksGenuine)
        assertFalse(fp.evaluate(null).looksGenuine)
    }
}

class StatusClassifierTest {

    private val genuine = FingerprintResult(5, listOf("Titel"), emptyList())

    private fun probe(
        code: Int? = 200,
        latency: Long? = 400,
        tls: Boolean? = true,
        failure: HttpFailure? = null,
        fingerprint: FingerprintResult? = genuine,
        block: BlockAssessment = BlockAssessment.NONE,
    ) = ProbeResult("a.example", 0, code, latency, tls, fingerprint, failure, null, block)

    @Test
    fun `Vertrauen geht vor Erreichbarkeit`() {
        assertEquals(DomainStatus.FRAUDULENT, StatusClassifier.classify(Trust.FRAUDULENT, false, probe()))
        assertEquals(DomainStatus.UNCONFIRMED, StatusClassifier.classify(Trust.UNCONFIRMED, false, probe()))
    }

    @Test
    fun `online, langsam, offline`() {
        assertEquals(DomainStatus.ONLINE, StatusClassifier.classify(Trust.CONFIRMED, false, probe()))
        assertEquals(DomainStatus.SLOW, StatusClassifier.classify(Trust.CONFIRMED, false, probe(latency = 5_000)))
        assertEquals(DomainStatus.OFFLINE, StatusClassifier.classify(Trust.CONFIRMED, false, probe(code = 503)))
        assertEquals(
            DomainStatus.OFFLINE,
            StatusClassifier.classify(Trust.CONFIRMED, false, probe(code = null, failure = HttpFailure.CONNECTION_REFUSED)),
        )
    }

    @Test
    fun `eindeutige Sperre ergibt BLOCKED`() {
        val blocked = BlockAssessment(pathBlock = PathBlockKind.BLOCK_PAGE_REDIRECT)
        assertEquals(DomainStatus.BLOCKED, StatusClassifier.classify(Trust.CONFIRMED, false, probe(block = blocked)))
    }

    @Test
    fun `per DoH umgangene DNS-Sperre ist online`() {
        val bypassed = BlockAssessment(dnsBlock = DnsBlockKind.NXDOMAIN)
        assertEquals(DomainStatus.ONLINE, StatusClassifier.classify(Trust.CONFIRMED, false, probe(block = bypassed)))
    }

    @Test
    fun `fehlender Fingerprint oder kaputtes TLS ist verdaechtig`() {
        val parked = FingerprintResult(0, emptyList(), listOf("Parking"))
        assertEquals(DomainStatus.SUSPICIOUS, StatusClassifier.classify(Trust.CONFIRMED, false, probe(fingerprint = parked)))
        assertEquals(
            DomainStatus.SUSPICIOUS,
            StatusClassifier.classify(Trust.CONFIRMED, false, probe(code = null, tls = false, failure = HttpFailure.TLS)),
        )
    }

    @Test
    fun `Onion ohne Probe braucht Tor`() {
        assertEquals(DomainStatus.TOR_ONLY, StatusClassifier.classify(Trust.CONFIRMED, true, null))
    }
}

class DomainProberTest {

    private lateinit var server: MockWebServer
    private val prober = DomainProber(SiteFingerprint(), BlockDetector(BlockSignatures()))

    // Sicherer DNS liefert eine öffentliche IP; verbunden wird trotzdem lokal zum MockWebServer.
    private val publicDoh = Dns { listOf(InetAddress.getByName("198.51.100.10")) }

    private fun clients(system: Dns = publicDoh) = object : NetworkClients {
        override val http = OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).build()
        override val systemDns = system
        override val secureDns = publicDoh
    }

    @Before fun setUp() { server = MockWebServer().apply { start() } }
    @After fun tearDown() { server.close() }

    @Test
    fun `erreichbare echte Seite`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body(Fixtures.read("genuine_home.html")).build())
        val r = prober.probe(server.url("/"), clients())
        assertEquals(200, r.httpCode)
        assertNotNull(r.latencyMs)
        assertNull(r.failure)
        assertTrue(r.fingerprint!!.looksGenuine)
        assertNull("http -> kein TLS-Urteil", r.tlsValid)
    }

    @Test
    fun `Weiterleitung auf Sperrseite wird erkannt`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", server.url("/sperre").toString()).build())
        server.enqueue(MockResponse.Builder().code(200).body("<html>Clearingstelle Urheberrecht im Internet</html>").build())
        val r = prober.probe(server.url("/"), clients())
        assertEquals(PathBlockKind.BLOCK_PAGE_CONTENT, r.block.pathBlock)
    }

    @Test
    fun `Provider-DNS-Sperre wird gemeldet, Seite trotzdem erreichbar`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body(Fixtures.read("genuine_home.html")).build())
        val blockingSystemDns = Dns { throw UnknownHostException("NXDOMAIN") }
        val r = prober.probe(server.url("/"), clients(blockingSystemDns))
        assertEquals(DnsBlockKind.NXDOMAIN, r.block.dnsBlock)
        assertTrue(r.block.dnsBlockBypassed)
        assertEquals(DomainStatus.ONLINE, StatusClassifier.classify(Trust.CONFIRMED, false, r))
    }

    @Test
    fun `Server antwortet nicht`() = runBlocking {
        val url = server.url("/")
        server.close()
        val r = prober.probe(url, clients())
        assertNull(r.httpCode)
        assertEquals(HttpFailure.CONNECTION_REFUSED, r.failure)
    }
}
