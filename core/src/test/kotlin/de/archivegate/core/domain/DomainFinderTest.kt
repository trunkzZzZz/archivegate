package de.archivegate.core.domain

import de.archivegate.core.Fixtures
import de.archivegate.core.block.BlockDetector
import de.archivegate.core.block.BlockSignatures
import de.archivegate.core.model.DomainStatus
import de.archivegate.core.model.SourceId
import de.archivegate.core.model.Trust
import de.archivegate.core.net.NetworkClients
import de.archivegate.core.probe.DomainProber
import de.archivegate.core.probe.SiteFingerprint
import de.archivegate.core.source.DomainSources
import de.archivegate.core.source.SourceEndpoints
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.Collections

/**
 * Simuliert das ganze Netz: Ein Interceptor leitet jeden Host auf den MockWebServer um
 * und merkt sich den Original-Host im Header, der Dispatcher antwortet je nach Host.
 */
class DomainFinderTest {

    private lateinit var server: MockWebServer
    private val requestedHosts: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val pages = mutableMapOf<String, MockResponse>()

    private val wikidataJson = """
        {"entities":{"Q1":{"claims":{"P856":[
          {"mainsnak":{"datavalue":{"value":"https://real.example/"}},"rank":"preferred"},
          {"mainsnak":{"datavalue":{"value":"https://phish.example/"}},"rank":"normal"}
        ]}}}}
    """.trimIndent()

    private val wikipediaJson = """
        {"parse":{"wikitext":"{{Infobox website\n| website = {{plainlist|\n* {{URL|https://real.example}}\n* {{URL|https://second.example}}\n}}\n}}"}}
    """.trimIndent()

    private val faq = """
        <h3 id="mirrors">Mirrors</h3>
        <p>Currently our official mirrors are:<br>
          - <a href="https://real.example">real.example</a><br>
          - <a href="https://second.example">second.example</a><br>
          - <a href="https://third.example">third.example</a><br></p>
        <p><strong>Fraudulent</strong><br>
          - phish.example (DO NOT USE): Steals your donations.</p>
        <h3 id="next">Next</h3>
    """.trimIndent()

    @Before
    fun setUp() {
        pages["www.wikidata.org/w/api.php"] = ok(wikidataJson)
        pages["en.wikipedia.org/w/api.php"] = ok(wikipediaJson)
        pages["real.example/"] = ok(Fixtures.read("genuine_home.html"))
        pages["real.example/faq"] = ok(faq)
        pages["second.example/"] = ok(Fixtures.read("genuine_home.html"))
        pages["third.example/"] = ok(Fixtures.read("parked.html"))
        pages["phish.example/"] = ok(Fixtures.read("genuine_home.html"))
        pages["phish.example/faq"] = ok(faq.replace("phish.example (DO NOT USE)", "real.example (DO NOT USE)"))

        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val host = request.headers["X-Orig-Host"].orEmpty()
                requestedHosts += host + request.url.encodedPath
                return pages[host + request.url.encodedPath] ?: MockResponse.Builder().code(404).build()
            }
        }
        server.start()
    }

    @After fun tearDown() = server.close()

    private fun ok(body: String) = MockResponse.Builder().code(200).body(body).build()

    private fun clients(): NetworkClients {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val original = chain.request()
            val rewritten = original.url.newBuilder()
                .scheme("http").host(server.hostName).port(server.port).build()
            chain.proceed(original.newBuilder().url(rewritten).header("X-Orig-Host", original.url.host).build())
        }.build()
        val publicDns = Dns { listOf(InetAddress.getByName("198.51.100.10")) }
        return object : NetworkClients {
            override val http = http
            override val systemDns = publicDns
            override val secureDns = publicDns
        }
    }

    private val finder = DomainFinder(
        DomainSources(SourceEndpoints()),
        DomainConsensus(),
        DomainProber(SiteFingerprint(), BlockDetector(BlockSignatures())),
    )

    @Test
    fun `vollstaendiger Lauf mit Konsens, Spiegelliste und Betrugsliste`() = runBlocking {
        val report = finder.run(clients())
        val byHost = report.domains.associateBy { it.candidate.host }

        // Wikidata + Wikipedia + Spiegelliste
        assertEquals(Trust.CONFIRMED, byHost.getValue("real.example").candidate.trust)
        assertEquals(DomainStatus.ONLINE, byHost.getValue("real.example").status)
        assertEquals(3, byHost.getValue("real.example").candidate.sources.size)

        // Wikipedia + Spiegelliste
        assertEquals(Trust.CONFIRMED, byHost.getValue("second.example").candidate.trust)

        // nur Spiegelliste -> unbestätigt
        assertEquals(DomainStatus.UNCONFIRMED, byHost.getValue("third.example").status)

        // in Wikidata eingetragen, aber von der offiziellen Liste als Betrug gemeldet
        assertEquals(DomainStatus.FRAUDULENT, byHost.getValue("phish.example").status)
        assertNull("Betrugsdomains werden nicht kontaktiert", byHost.getValue("phish.example").probe)
        assertFalse(requestedHosts.any { it.startsWith("phish.example") })

        assertTrue(report.sources.any { it.source == SourceId.MIRROR_LIST && it.error == null })
    }

    @Test
    fun `Spiegelliste wird nur von bestaetigten Domains gelesen`() = runBlocking {
        pages["real.example/"] = ok(Fixtures.read("parked.html")) // echte Domain geparkt
        pages["second.example/"] = ok(Fixtures.read("parked.html"))
        val report = finder.run(clients())

        assertFalse(requestedHosts.any { it.endsWith("/faq") })
        val mirror = report.sources.single { it.source == SourceId.MIRROR_LIST }
        assertTrue(mirror.error!!.contains("keine bestätigte"))
        assertEquals(DomainStatus.SUSPICIOUS, report.domains.single { it.candidate.host == "real.example" }.status)
    }

    @Test
    fun `Onion-Seed wird ohne Tor nicht geprueft`() = runBlocking {
        val onion = "b".repeat(56) + ".onion"
        val report = finder.run(clients(), onionSeeds = listOf(onion))
        val found = report.domains.single { it.candidate.host == onion }
        assertEquals(DomainStatus.UNCONFIRMED, found.status) // nur eine Quelle
        assertNull(found.probe)
    }

    @Test
    fun `alle Quellen ausgefallen wird gemeldet`() = runBlocking {
        pages.clear()
        val report = finder.run(clients())
        assertTrue(report.allSourcesFailed)
        assertTrue(report.domains.isEmpty())
    }
}
