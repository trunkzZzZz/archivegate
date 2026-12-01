package de.archivegate.net

import de.archivegate.browser.BrowserRoute
import de.archivegate.browser.GateExtension
import de.archivegate.core.model.DomainStatus
import de.archivegate.core.model.Trust
import de.archivegate.core.net.FailureKind
import de.archivegate.core.net.FallbackDecision
import de.archivegate.core.net.NetworkTier
import de.archivegate.data.db.DomainDao
import de.archivegate.data.db.DomainEntity
import de.archivegate.data.settings.AppSettings
import de.archivegate.data.settings.SettingsRepository
import de.archivegate.net.tor.TorController
import de.archivegate.net.tor.TorState
import de.archivegate.net.wg.WgState
import de.archivegate.net.wg.WireGuardManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkControllerTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val settingsFlow = MutableStateFlow(AppSettings())
    private val torState = MutableStateFlow<TorState>(TorState.Off)
    private val routes = mutableListOf<BrowserRoute>()

    private val settings = mockk<SettingsRepository> { every { settings } returns settingsFlow }
    private val tor = mockk<TorController>(relaxed = true) { every { state } returns torState }
    private val wireGuard = mockk<WireGuardManager>(relaxed = true) {
        every { state } returns MutableStateFlow<WgState>(WgState.Down)
        coEvery { activeProfile() } returns null
    }
    private val gate = mockk<GateExtension> { every { setRoute(any()) } answers { routes += firstArg<BrowserRoute>() } }
    private val dao = mockk<DomainDao> { coEvery { getAll() } returns listOf(domain("archive.example")) }

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.controller() = NetworkController(settings, tor, wireGuard, gate, dao, backgroundScope)

    @Test
    fun `Start mit DoH setzt direkte Route`() = runTest(dispatcher) {
        val c = controller()
        assertEquals(NetworkTier.DOH, c.state.value.tier)
        assertEquals(NetStatus.READY, c.state.value.status)
        assertEquals(BrowserRoute.Direct, routes.last())
    }

    @Test
    fun `Tor bereit setzt SOCKS-Route`() = runTest(dispatcher) {
        coEvery { tor.start() } returns 9050
        settingsFlow.value = AppSettings(networkTier = NetworkTier.TOR)
        val c = controller()
        assertEquals(BrowserRoute.Socks("127.0.0.1", 9050), routes.last())
        assertEquals(NetStatus.READY, c.state.value.status)
        assertFalse(c.state.value.killSwitchActive)
    }

    @Test
    fun `Tor-Start scheitert - Kill-Switch, nie direkte Route`() = runTest(dispatcher) {
        coEvery { tor.start() } returns null
        settingsFlow.value = AppSettings(networkTier = NetworkTier.TOR)
        val c = controller()
        assertTrue(routes.last() is BrowserRoute.Block)
        assertFalse("nach dem Sperren nie wieder direkt", routes.contains(BrowserRoute.Direct))
        assertTrue(c.state.value.killSwitchActive)
        assertEquals(NetStatus.FAILED, c.state.value.status)
    }

    @Test
    fun `Tor stirbt im Betrieb - Kill-Switch`() = runTest(dispatcher) {
        coEvery { tor.start() } returns 9050
        settingsFlow.value = AppSettings(networkTier = NetworkTier.TOR)
        val c = controller()
        torState.value = TorState.Failed("Tor wurde unerwartet beendet")
        assertTrue(routes.last() is BrowserRoute.Block)
        assertTrue(c.state.value.killSwitchActive)
    }

    @Test
    fun `Sperre einer Archiv-Domain eskaliert von DoH zu Tor`() = runTest(dispatcher) {
        coEvery { tor.start() } returns 9050
        val c = controller()
        val d = c.reportFailure("archive.example", FailureKind.DNS_NOT_FOUND)
        assertEquals(NetworkTier.TOR, (d as FallbackDecision.SwitchTo).tier)
        coVerify { tor.start() }
        assertEquals(BrowserRoute.Socks("127.0.0.1", 9050), routes.last())
    }

    @Test
    fun `fremde Domain loest keinen Wechsel aus`() = runTest(dispatcher) {
        val c = controller()
        val before = routes.size
        val d = c.reportFailure("vertippt.example", FailureKind.DNS_NOT_FOUND)
        assertTrue(d is FallbackDecision.Stay)
        assertEquals(before, routes.size)
        assertEquals(NetworkTier.DOH, c.state.value.tier)
    }

    @Test
    fun `WireGuard ohne Profil - Kill-Switch statt Direktverbindung`() = runTest(dispatcher) {
        settingsFlow.value = AppSettings(networkTier = NetworkTier.WIREGUARD)
        val c = controller()
        assertTrue(routes.last() is BrowserRoute.Block)
        assertTrue(c.state.value.killSwitchActive)
    }

    @Test
    fun `Profil-Import bei gewaehltem WireGuard baut den Tunnel auf`() = runTest(dispatcher) {
        settingsFlow.value = AppSettings(networkTier = NetworkTier.WIREGUARD)
        val c = controller()
        assertTrue("ohne Profil: Kill-Switch", c.state.value.killSwitchActive)

        coEvery { wireGuard.activeProfile() } returns "NL-1"
        every { wireGuard.permissionIntent() } returns null
        coEvery { wireGuard.up() } returns true
        settingsFlow.value = settingsFlow.value.copy(wgActiveProfile = "NL-1")

        coVerify { wireGuard.up() }
        assertEquals(BrowserRoute.Direct, routes.last())
        assertEquals(NetStatus.READY, c.state.value.status)
        assertFalse(c.state.value.killSwitchActive)
    }

    private fun domain(host: String) = DomainEntity(
        host = host, url = "https://$host/", trust = Trust.CONFIRMED, status = DomainStatus.ONLINE,
        sources = "WIKIDATA,WIKIPEDIA", sourceDetails = "", carriedSources = "", fraudReportedBy = null,
        httpCode = 200, latencyMs = 100, tlsValid = true, fingerprintScore = 5, fingerprintNotes = null,
        dnsBlock = null, pathBlock = null, blockEvidence = null, failure = null,
        lastCheckedAt = 0, firstSeenAt = 0, lastListedAt = 0,
    )
}
