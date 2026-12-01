package de.archivegate.core.net

import de.archivegate.core.block.BlockAssessment
import de.archivegate.core.block.DnsBlockKind
import de.archivegate.core.block.PathBlockKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TierFallbackPolicyTest {

    private val all = NetworkTier.entries.toSet()

    @Test
    fun `DNS-Sperre bei DoH eskaliert zu Tor`() {
        val d = TierFallbackPolicy.decide(NetworkTier.DOH, FailureKind.DNS_NOT_FOUND, all)
        assertEquals(FallbackDecision.SwitchTo(NetworkTier.TOR, "Domain lässt sich nicht auflösen"), d)
    }

    @Test
    fun `Sperrseite eskaliert`() {
        val d = TierFallbackPolicy.decide(NetworkTier.DOH, FailureKind.BLOCK_PAGE, all)
        assertTrue(d is FallbackDecision.SwitchTo)
    }

    @Test
    fun `Timeout, Reset und Ablehnung ohne Beleg wechseln bei DoH nicht`() {
        for (kind in listOf(FailureKind.TIMEOUT, FailureKind.CONNECTION_RESET, FailureKind.CONNECTION_REFUSED)) {
            val d = TierFallbackPolicy.decide(NetworkTier.DOH, kind, all)
            assertTrue("$kind darf ohne Beleg nicht zu Tor führen", d is FallbackDecision.Stay)
        }
    }

    @Test
    fun `Timeout auf Tor bleibt ein Ausfallsignal`() {
        val d = TierFallbackPolicy.decide(NetworkTier.TOR, FailureKind.TIMEOUT, all)
        assertEquals(NetworkTier.WIREGUARD, (d as FallbackDecision.SwitchTo).tier)
    }

    @Test
    fun `Timeout wird ignoriert, wenn der Prober eine normale Antwort belegt`() {
        val d = TierFallbackPolicy.decide(NetworkTier.DOH, FailureKind.TIMEOUT, all, assessment = BlockAssessment.NONE)
        assertTrue(d is FallbackDecision.Stay)
    }

    @Test
    fun `Timeout mit DNS-Sperrbeleg eskaliert`() {
        val evidence = BlockAssessment(dnsBlock = DnsBlockKind.NXDOMAIN, pathBlock = PathBlockKind.CONNECTION_FAILURE)
        val d = TierFallbackPolicy.decide(NetworkTier.DOH, FailureKind.TIMEOUT, all, assessment = evidence)
        assertTrue(d is FallbackDecision.SwitchTo)
    }

    @Test
    fun `TLS-Fehler fuehren nie zu einem Wechsel`() {
        val d = TierFallbackPolicy.decide(NetworkTier.DOH, FailureKind.TLS, all)
        assertTrue(d is FallbackDecision.Stay)
    }

    @Test
    fun `ohne Automatik kein Wechsel`() {
        val d = TierFallbackPolicy.decide(NetworkTier.DOH, FailureKind.DNS_NOT_FOUND, all, autoFallback = false)
        assertTrue(d is FallbackDecision.Stay)
    }

    @Test
    fun `nicht eingerichtete Stufen werden uebersprungen`() {
        val d = TierFallbackPolicy.decide(NetworkTier.DOH, FailureKind.BLOCK_PAGE, setOf(NetworkTier.DOH, NetworkTier.WIREGUARD))
        assertEquals(NetworkTier.WIREGUARD, (d as FallbackDecision.SwitchTo).tier)
    }

    @Test
    fun `bereits versuchte Stufe wird nicht erneut gewaehlt`() {
        val d = TierFallbackPolicy.decide(NetworkTier.DOH, FailureKind.BLOCK_PAGE, all, alreadyTried = setOf(NetworkTier.TOR))
        assertEquals(NetworkTier.WIREGUARD, (d as FallbackDecision.SwitchTo).tier)
    }

    @Test
    fun `Tor-Ausfall eskaliert zu WireGuard, nie zurueck zu DoH`() {
        val d = TierFallbackPolicy.decide(NetworkTier.TOR, FailureKind.PROXY, all)
        assertEquals(NetworkTier.WIREGUARD, (d as FallbackDecision.SwitchTo).tier)
        val d2 = TierFallbackPolicy.decide(NetworkTier.TOR, FailureKind.PROXY, setOf(NetworkTier.DOH, NetworkTier.TOR))
        assertTrue("Kill-Switch statt Rückfall", d2 is FallbackDecision.GiveUp)
        assertTrue(d2.reason.contains("Kill-Switch"))
    }

    @Test
    fun `hoechste Stufe kann nicht weiter eskalieren`() {
        val d = TierFallbackPolicy.decide(NetworkTier.WIREGUARD, FailureKind.TIMEOUT, all)
        assertTrue(d is FallbackDecision.GiveUp)
    }
}

class TorConfigTest {

    private val obfs4 = "obfs4 212.83.43.95:443 BFE712113A72899AD685764B211FACD30FF52C31 cert=ayq0XzCw/oTE iat-mode=1"

    @Test
    fun `Bridge-Zeilen werden geparst`() {
        val b = BridgeLine.parse("Bridge $obfs4")!!
        assertEquals("obfs4", b.transport)
        assertEquals("212.83.43.95:443", b.address)
        assertEquals("1", b.args["iat-mode"])
        assertEquals(obfs4, b.raw)
    }

    @Test
    fun `Muell und Kommentare werden verworfen`() {
        assertNull(BridgeLine.parse(""))
        assertNull(BridgeLine.parse("# obfs4 1.2.3.4:1 X"))
        assertNull(BridgeLine.parse("obfs4 keine-adresse FP"))
    }

    @Test
    fun `Moat-Antwort wird gelesen`() {
        val json = """{"obfs4":["$obfs4","kaputt"],"snowflake":["snowflake 192.0.2.4:80 8838 fingerprint=8838 url=https://x.example/ fronts=a.example ice=stun:s.example:3478"],"leer":[]}"""
        val bridges = MoatBridges.parse(json)
        assertEquals(1, bridges.getValue("obfs4").size)
        assertEquals("https://x.example/", bridges.getValue("snowflake").single().args["url"])
        assertTrue("leer" !in bridges)
    }

    @Test
    fun `torrc mit Bridges und Transport-Ports`() {
        val torrc = TorrcBuilder.build(listOf(BridgeLine.parse(obfs4)!!), mapOf("obfs4" to 47351))
        assertTrue(torrc.contains("UseBridges 1"))
        assertTrue(torrc.contains("ClientTransportPlugin obfs4 socks5 127.0.0.1:47351"))
        assertTrue(torrc.contains("Bridge $obfs4"))
    }

    @Test
    fun `SETCONF mit vanilla-Bridge leert Transport-Plugins`() {
        val vanilla = "192.0.2.1:443 0000000000000000000000000000000000000000"
        val cmds = TorrcBuilder.reconfigureCommands(listOf(BridgeLine.parse(vanilla)!!), emptyMap())
        assertEquals(
            listOf(TorConfCommand.Set(listOf("UseBridges 1", "Bridge $vanilla")), TorConfCommand.Reset(listOf("ClientTransportPlugin"))),
            cmds,
        )
    }

    @Test
    fun `torrc ohne Bridges nutzt Tor direkt`() {
        assertEquals(listOf("UseBridges 0"), TorrcBuilder.bridgeConf(emptyList(), emptyMap()))
        // Laufzeit-Umschaltung auf "keine Bridges": erst UseBridges 0, dann Listen leeren.
        assertEquals(
            listOf(TorConfCommand.Set(listOf("UseBridges 0")), TorConfCommand.Reset(listOf("Bridge", "ClientTransportPlugin"))),
            TorrcBuilder.reconfigureCommands(emptyList(), emptyMap()),
        )
        val torrc = TorrcBuilder.build(emptyList(), emptyMap())
        assertTrue(!torrc.contains("UseBridges"))
        assertTrue(torrc.contains("ClientOnly 1"))
        assertTrue("Circuit länger halten (weniger Captchas)", torrc.contains("MaxCircuitDirtiness 3600"))
    }

    @Test
    fun `Bridges ohne laufenden Transport werden weggelassen`() {
        val torrc = TorrcBuilder.build(listOf(BridgeLine.parse(obfs4)!!), emptyMap())
        assertTrue(!torrc.contains("Bridge "))
    }

    @Test
    fun `Bootstrap-Fortschritt wird gelesen`() {
        val s = BootstrapStatus.parse("NOTICE BOOTSTRAP PROGRESS=45 TAG=requesting_descriptors SUMMARY=\"Asking for relay descriptors\"")!!
        assertEquals(45, s.progress)
        assertEquals("Asking for relay descriptors", s.summary)
        assertNull(BootstrapStatus.parse("garbage"))
    }
}
