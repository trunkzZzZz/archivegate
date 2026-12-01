package de.archivegate.net.wg

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import dagger.hilt.android.qualifiers.ApplicationContext
import de.archivegate.core.net.WgConfigText
import de.archivegate.core.net.WgHealth
import de.archivegate.core.net.WgSample
import de.archivegate.di.ApplicationScope
import de.archivegate.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import javax.inject.Inject
import javax.inject.Singleton

sealed interface WgState {
    data object Down : WgState
    data class Up(val profile: String) : WgState
    data class Failed(val message: String) : WgState
}

/**
 * WireGuard über die offizielle Tunnel-Bibliothek (GoBackend + VpnService).
 * Profile liegen im privaten App-Speicher (enthalten den privaten Schlüssel; Backup ist
 * app-weit deaktiviert). Beim Import wird Split-Tunneling erzwungen: nur ArchiveGate.
 */
@Singleton
class WireGuardManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val dir = File(context.filesDir, "wireguard").apply { mkdirs() }
    private val backend by lazy { GoBackend(context) }

    private val _state = MutableStateFlow<WgState>(WgState.Down)
    val state: StateFlow<WgState> = _state.asStateFlow()

    private val _profiles = MutableStateFlow(listProfiles())
    val profiles: StateFlow<List<String>> = _profiles.asStateFlow()

    private var tunnel: AppTunnel? = null
    private var monitor: Job? = null

    suspend fun activeProfile(): String? = settings.settings.first().wgActiveProfile?.takeIf { it in _profiles.value }

    /** @return Profilname oder Fehlermeldung. */
    suspend fun import(text: String, suggestedName: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(WgConfigText.looksLikeWireGuard(text)) { "Keine WireGuard-Konfiguration ([Interface]/[Peer]/PrivateKey fehlen)" }
            val restricted = WgConfigText.restrictToApp(text, context.packageName)
            parse(restricted) // validiert Schlüssel, Adressen, Endpunkt
            val name = uniqueName(WgConfigText.profileName(suggestedName))
            File(dir, "$name.conf").writeText(restricted)
            _profiles.value = listProfiles()
            if (activeProfile() == null) settings.setWgActiveProfile(name)
            name
        }
    }

    suspend fun delete(name: String) = withContext(Dispatchers.IO) {
        if (activeProfile() == name) {
            down()
            settings.setWgActiveProfile(null)
        }
        File(dir, "$name.conf").delete()
        _profiles.value = listProfiles()
    }

    suspend fun select(name: String) = settings.setWgActiveProfile(name)

    /** Intent für die System-Abfrage der VPN-Berechtigung, oder null wenn bereits erteilt. */
    fun permissionIntent(): Intent? = VpnService.prepare(context)

    /**
     * Baut den Tunnel auf und meldet erst Erfolg, wenn der Server per Handshake geantwortet hat.
     * Ein Tunnel zu einem toten Server wäre sonst formal "UP", Seiten liefen ins Leere.
     */
    suspend fun up(): Boolean = withContext(Dispatchers.IO) {
        try {
            val name = activeProfile() ?: error("Kein WireGuard-Profil ausgewählt")
            val config = parse(File(dir, "$name.conf").readText())
            stopMonitor()
            tunnel?.let { runCatching { backend.setState(it, Tunnel.State.DOWN, null) } }
            val t = AppTunnel(name).also { tunnel = it }
            val startedAt = System.currentTimeMillis()
            backend.setState(t, Tunnel.State.UP, config)
            if (!awaitHandshake(t, startedAt)) {
                runCatching { backend.setState(t, Tunnel.State.DOWN, null) }
                tunnel = null
                _state.value = WgState.Failed("WireGuard-Server antwortet nicht (kein Handshake in 15 s)")
                return@withContext false
            }
            _state.value = WgState.Up(name)
            startMonitor(t)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "WireGuard-Start fehlgeschlagen", e)
            _state.value = WgState.Failed(e.message ?: e::class.simpleName.orEmpty())
            false
        }
    }

    suspend fun down() = withContext(Dispatchers.IO) {
        stopMonitor()
        tunnel?.let { runCatching { backend.setState(it, Tunnel.State.DOWN, null) } }
        tunnel = null
        _state.value = WgState.Down
    }

    /**
     * WireGuard verhandelt erst, wenn Verkehr anliegt. Ein kurzer Verbindungsversuch zum
     * eingestellten DoH-Anbieter (läuft durch den Tunnel, denn die App ist darin) löst den
     * Handshake aus; danach wird die Peer-Statistik abgefragt.
     */
    private suspend fun awaitHandshake(t: AppTunnel, startedAt: Long): Boolean {
        triggerTraffic()
        val deadline = startedAt + WgHealth.INITIAL_HANDSHAKE_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            sample(t)?.let { if (WgHealth.initialHandshakeDone(it, startedAt)) return true }
            delay(HANDSHAKE_POLL_MS)
        }
        return false
    }

    private suspend fun triggerTraffic() {
        val host = settings.settings.first().dohResolver.bootstrap.firstOrNull { '.' in it } ?: FALLBACK_PROBE_HOST
        runCatching {
            Socket().use { it.connect(InetSocketAddress(host, 443), PROBE_TIMEOUT_MS) }
        } // Ergebnis egal: Es geht nur darum, dass ein Paket in den Tunnel geht.
    }

    /** Im Betrieb: sendet die App, ohne dass der Server noch verhandelt, ist er weg -> Kill-Switch. */
    private fun startMonitor(t: AppTunnel) {
        monitor = scope.launch(Dispatchers.IO) {
            var previous = sample(t) ?: return@launch
            while (isActive && tunnel === t) {
                delay(MONITOR_INTERVAL_MS)
                val current = sample(t) ?: continue
                if (WgHealth.serverLost(previous, current)) {
                    Log.w(TAG, "WireGuard-Server antwortet nicht mehr")
                    _state.value = WgState.Failed("WireGuard-Server antwortet nicht mehr")
                    return@launch
                }
                previous = current
            }
        }
    }

    private fun stopMonitor() {
        monitor?.cancel()
        monitor = null
    }

    private fun sample(t: AppTunnel): WgSample? = runCatching {
        val stats = backend.getStatistics(t)
        val peers = stats.peers().mapNotNull { stats.peer(it) }
        WgSample(
            atMillis = System.currentTimeMillis(),
            latestHandshakeMillis = peers.maxOfOrNull { it.latestHandshakeEpochMillis() } ?: 0L,
            rxBytes = stats.totalRx(),
            txBytes = stats.totalTx(),
        )
    }.getOrNull()

    private fun parse(text: String): Config = Config.parse(text.byteInputStream())

    private fun listProfiles(): List<String> =
        dir.listFiles { f -> f.extension == "conf" }.orEmpty().map { it.nameWithoutExtension }.sorted()

    private fun uniqueName(base: String): String {
        var name = base
        var i = 2
        while (File(dir, "$name.conf").exists()) name = (base.take(13) + "_" + i++)
        return name
    }

    private inner class AppTunnel(private val name: String) : Tunnel {
        override fun getName() = name

        override fun onStateChange(newState: Tunnel.State) {
            // Tunnel vom System beendet (z. B. anderes VPN gestartet) -> Kill-Switch im NetworkController.
            if (newState == Tunnel.State.DOWN && tunnel === this) {
                _state.value = WgState.Failed("WireGuard-Tunnel wurde getrennt")
            }
        }
    }

    companion object {
        private const val TAG = "WireGuard"
        private const val HANDSHAKE_POLL_MS = 500L
        private const val MONITOR_INTERVAL_MS = 20_000L
        private const val PROBE_TIMEOUT_MS = 3_000
        private const val FALLBACK_PROBE_HOST = "1.1.1.1"
    }
}
