package de.archivegate.net

import android.util.Log
import de.archivegate.browser.BrowserRoute
import de.archivegate.browser.GateExtension
import de.archivegate.core.block.BlockAssessment
import de.archivegate.core.domain.HostNormalizer
import de.archivegate.core.net.FailureKind
import de.archivegate.core.net.FallbackDecision
import de.archivegate.core.net.NetworkTier
import de.archivegate.core.net.TierFallbackPolicy
import de.archivegate.data.db.DomainDao
import de.archivegate.data.settings.SettingsRepository
import de.archivegate.di.ApplicationScope
import de.archivegate.net.tor.TorController
import de.archivegate.net.tor.TorState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

enum class NetStatus { CONNECTING, READY, FAILED }

data class NetworkState(
    val tier: NetworkTier,
    val status: NetStatus,
    val detail: String? = null,
    /** Tor-Bootstrap in Prozent, solange verbunden wird. */
    val progress: Int? = null,
    /** SOCKS-Port, wenn Tor bereit ist. */
    val socksPort: Int? = null,
) {
    /** Anonymisierende Stufe ausgefallen: alles ist blockiert. */
    val killSwitchActive: Boolean get() = tier.anonymizing && status != NetStatus.READY
}

sealed interface NetworkEvent {
    data class Switched(val from: NetworkTier, val to: NetworkTier, val reason: String) : NetworkEvent
    data class KillSwitch(val tier: NetworkTier, val reason: String) : NetworkEvent
}

/**
 * Einzige Stelle, die über die aktive Netzwerkstufe entscheidet. Setzt die Browser-Route
 * (Gate-Erweiterung) und liefert den Status für die App-eigenen Verbindungen.
 *
 * Kill-Switch: Solange eine anonymisierende Stufe nicht bereit ist, steht die Browser-Route
 * auf "block" und die App-Clients verweigern jede Anfrage – es gibt keinen stillen Rückfall
 * auf die normale Verbindung.
 */
@Singleton
class NetworkController @Inject constructor(
    private val settings: SettingsRepository,
    private val tor: TorController,
    private val gate: GateExtension,
    private val domains: DomainDao,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(NetworkState(NetworkTier.DOH, NetStatus.CONNECTING))
    val state: StateFlow<NetworkState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<NetworkEvent>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<NetworkEvent> = _events.asSharedFlow()

    private val switchLock = Mutex()
    /** Pro Vorfall bereits versuchte Stufen – verhindert Wechselschleifen. */
    private val tried = mutableSetOf<NetworkTier>()

    init {
        // Gewählte Startstufe und Bridge-Einstellungen beobachten; Änderung = Neustart der Stufe.
        scope.launch {
            var lastTier: NetworkTier? = null
            var lastBridges: Pair<Any, String>? = null
            settings.settings
                .map { Triple(it.networkTier, it.bridgeMode, it.customBridges) }
                .distinctUntilChanged()
                .collect { (tier, mode, custom) ->
                    val bridgesChanged = lastBridges != null && lastBridges != (mode to custom)
                    lastBridges = mode to custom
                    when {
                        tier != lastTier -> {
                            lastTier = tier
                            tried.clear()
                            activate(tier)
                        }
                        // Bridges geändert, während Tor läuft: Tor mit neuer Konfiguration neu starten.
                        bridgesChanged && _state.value.tier == NetworkTier.TOR -> {
                            tor.stop()
                            activate(NetworkTier.TOR)
                        }
                    }
                }
        }
        // Tor stirbt im Betrieb -> Kill-Switch.
        scope.launch {
            tor.state.collect { t ->
                val s = _state.value
                if (s.tier != NetworkTier.TOR) return@collect
                when (t) {
                    is TorState.Starting -> _state.value = s.copy(status = NetStatus.CONNECTING, progress = t.progress, detail = t.summary)
                    is TorState.Failed -> if (s.status == NetStatus.READY) engageKillSwitch(NetworkTier.TOR, t.message)
                    else -> Unit
                }
            }
        }
    }

    /** Wartet, bis die aktuelle Stufe bereit (true) oder gescheitert (false) ist. */
    suspend fun awaitReady(timeoutMs: Long = 200_000): Boolean =
        withTimeoutOrNull(timeoutMs) { state.first { it.status != NetStatus.CONNECTING } }?.status == NetStatus.READY

    /** Manueller Wechsel (Status-Chip im Browser). Gilt bis zum nächsten Neustart. */
    fun switchTo(tier: NetworkTier) {
        scope.launch {
            tried.clear()
            activate(tier)
        }
    }

    /**
     * Ein Seitenaufruf ist gescheitert. Nur Hosts aus dem Domain-Finder lösen einen
     * Stufenwechsel aus – ein Tippfehler in der Adresszeile soll nicht Tor starten.
     */
    suspend fun reportFailure(host: String, kind: FailureKind, assessment: BlockAssessment? = null): FallbackDecision {
        val normalized = HostNormalizer.normalize(host)
        val known = normalized != null && domains.getAll().any { it.host == normalized }
        if (!known && kind != FailureKind.PROXY) return FallbackDecision.Stay("keine Archiv-Domain")

        val s = _state.value
        val decision = TierFallbackPolicy.decide(
            current = s.tier,
            failure = kind,
            available = availableTiers(),
            alreadyTried = tried,
            autoFallback = settings.settings.first().autoFallback,
            assessment = assessment,
        )
        Log.i(TAG, "Fehler $kind bei $host auf ${s.tier}: $decision")
        when (decision) {
            is FallbackDecision.SwitchTo -> {
                tried += s.tier
                _events.tryEmit(NetworkEvent.Switched(s.tier, decision.tier, decision.reason))
                activate(decision.tier)
            }
            is FallbackDecision.GiveUp -> if (s.tier.anonymizing) engageKillSwitch(s.tier, decision.reason)
            is FallbackDecision.Stay -> Unit
        }
        return decision
    }

    /** WireGuard wird erst angeboten, wenn ein Profil eingerichtet ist (Modul 3b). */
    private fun availableTiers(): Set<NetworkTier> = setOf(NetworkTier.DOH, NetworkTier.TOR)

    private suspend fun activate(tier: NetworkTier) = switchLock.withLock {
        when (tier) {
            NetworkTier.DOH -> {
                tor.stop()
                setRoute(BrowserRoute.Direct)
                _state.value = NetworkState(NetworkTier.DOH, NetStatus.READY)
            }
            NetworkTier.TOR -> {
                // Erst sperren, dann verbinden: während des Bootstraps geht nichts direkt raus.
                setRoute(BrowserRoute.Block("tor-starting"))
                _state.value = NetworkState(NetworkTier.TOR, NetStatus.CONNECTING, "Starte Tor …", progress = 0)
                val port = tor.start()
                if (port != null) {
                    setRoute(BrowserRoute.Socks(LOCALHOST, port))
                    _state.value = NetworkState(NetworkTier.TOR, NetStatus.READY, socksPort = port)
                } else {
                    val reason = (tor.state.value as? TorState.Failed)?.message ?: "Tor nicht erreichbar"
                    engageKillSwitch(NetworkTier.TOR, reason)
                }
            }
            NetworkTier.WIREGUARD -> {
                setRoute(BrowserRoute.Block("wireguard-missing"))
                engageKillSwitch(NetworkTier.WIREGUARD, "Kein WireGuard-Profil eingerichtet")
            }
        }
    }

    private suspend fun engageKillSwitch(tier: NetworkTier, reason: String) {
        setRoute(BrowserRoute.Block(reason))
        _state.value = NetworkState(tier, NetStatus.FAILED, reason)
        _events.tryEmit(NetworkEvent.KillSwitch(tier, reason))
    }

    private suspend fun setRoute(route: BrowserRoute) = withContext(Dispatchers.Main) { gate.setRoute(route) }

    companion object {
        private const val TAG = "Network"
        const val LOCALHOST = "127.0.0.1"
    }
}
