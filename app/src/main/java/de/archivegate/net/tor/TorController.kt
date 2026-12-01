package de.archivegate.net.tor

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import de.archivegate.core.net.BootstrapStatus
import de.archivegate.core.net.BridgeLine
import de.archivegate.core.net.TorConfCommand
import de.archivegate.core.net.TorrcBuilder
import de.archivegate.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.torproject.jni.TorService
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import IPtProxy.Controller as PtController
import IPtProxy.IPtProxy as Ipt
import IPtProxy.OnTransportEvents

sealed interface TorState {
    data object Off : TorState
    data class Starting(val progress: Int, val summary: String) : TorState
    data class Ready(val socksPort: Int) : TorState
    data class Failed(val message: String) : TorState
}

/**
 * Startet Tor (Guardian Project tor-android) im App-Prozess; der Browser nutzt den
 * SOCKS-Port über die Gate-Erweiterung.
 *
 * Tor wird pro Prozess nur EINMAL gestartet: Ein Stopp mit anschließendem Neustart im selben
 * Prozess ließ im Gerätetest die App abstürzen (Tor-Worker-Thread auf zerstörtem Mutex).
 * Danach wird wie im Tor Browser nur umkonfiguriert – `DisableNetwork 1` zum Pausieren,
 * `SETCONF` für neue Bridges.
 */
@Singleton
class TorController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val bridges: BridgeRepository,
) {
    private val _state = MutableStateFlow<TorState>(TorState.Off)
    val state: StateFlow<TorState> = _state.asStateFlow()

    private val lock = Mutex()
    private var connection: ServiceConnection? = null
    private var service: TorService? = null
    private var transports: PtController? = null
    private val runningTransports = mutableListOf<String>()

    /** Startet Tor und wartet auf vollständigen Bootstrap. @return SOCKS-Port oder null. */
    suspend fun start(): Int? = lock.withLock {
        (state.value as? TorState.Ready)?.let { return@withLock it.socksPort }
        _state.value = TorState.Starting(0, "Starte Tor …")
        try {
            val s = settings.settings.first()
            val bridgeLines = bridges.bridgesFor(s)
            val ports = startTransports(bridgeLines)
            val svc = service?.also { reconfigure(it, bridgeLines, ports) } ?: run {
                withContext(Dispatchers.IO) {
                    TorService.getTorrc(context).writeText(TorrcBuilder.build(bridgeLines, ports))
                }
                bind()
            }
            val port = withTimeoutOrNull(BOOTSTRAP_TIMEOUT_MS) { awaitBootstrap(svc) }
            if (port == null) {
                stopLocked()
                _state.value = TorState.Failed(
                    if (bridgeLines.isEmpty()) "Tor-Netz nicht erreichbar – in restriktiven Netzen Bridges aktivieren"
                    else "Tor-Verbindung über Bridges fehlgeschlagen",
                )
                return@withLock null
            }
            _state.value = TorState.Ready(port)
            port
        } catch (e: CancellationException) {
            stopLocked()
            _state.value = TorState.Off
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Tor-Start fehlgeschlagen", e)
            stopLocked()
            _state.value = TorState.Failed(e.message ?: e::class.simpleName.orEmpty())
            null
        }
    }

    suspend fun stop() = lock.withLock {
        stopLocked()
        _state.value = TorState.Off
    }

    /** Neue Tor-Identität (neue Circuits). */
    suspend fun newIdentity() = withContext(Dispatchers.IO) {
        runCatching { service?.torControlConnection?.signal("NEWNYM") }
    }

    private suspend fun bind(): TorService = suspendCancellableCoroutine { cont ->
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val svc = (binder as TorService.LocalBinder).service
                service = svc
                if (cont.isActive) cont.resume(svc)
            }

            override fun onServiceDisconnected(name: ComponentName) {
                // Tor-Prozess weg (z. B. Absturz): Kill-Switch greift über NetworkController.
                service = null
                _state.value = TorState.Failed("Tor wurde unerwartet beendet")
            }
        }
        connection = conn
        context.bindService(Intent(context, TorService::class.java), conn, Context.BIND_AUTO_CREATE)
        cont.invokeOnCancellation { runCatching { context.unbindService(conn) } }
    }

    /** Laufendes Tor pausiert -> neue Bridges setzen -> Netz wieder freigeben. */
    private suspend fun reconfigure(svc: TorService, lines: List<BridgeLine>, ports: Map<String, Int>) =
        withContext(Dispatchers.IO) {
            val ctl = svc.torControlConnection ?: error("Tor-Steuerverbindung nicht verfügbar")
            ctl.setConf("DisableNetwork", "1")
            TorrcBuilder.reconfigureCommands(lines, ports).forEach { cmd ->
                when (cmd) {
                    is TorConfCommand.Set -> ctl.setConf(cmd.lines)
                    is TorConfCommand.Reset -> ctl.resetConf(cmd.keys)
                }
            }
            ctl.setConf("DisableNetwork", "0")
        }

    /**
     * Wartet, bis Tor bereit ist, und liefert den SOCKS-Port. Bereit = Bootstrap 100 % UND ein
     * aufgebauter Circuit. Nach einer Pause meldet der Bootstrap-Status sofort 100 % aus dem
     * alten Lauf; Circuits dagegen schließt `DisableNetwork` – ein BUILT-Circuit ist also neu.
     */
    private suspend fun awaitBootstrap(svc: TorService): Int = withContext(Dispatchers.IO) {
        var port = -1
        while (port <= 0) {
            val ctl = svc.torControlConnection
            val status = runCatching { ctl?.getInfo("status/bootstrap-phase") }.getOrNull()?.let(BootstrapStatus::parse)
            if (status != null) {
                val built = status.progress >= 100 &&
                    runCatching { ctl?.getInfo("circuit-status") }.getOrNull().orEmpty()
                        .lineSequence().any { " BUILT " in it && "PURPOSE=GENERAL" in it }
                _state.value = TorState.Starting(if (built) 100 else status.progress.coerceAtMost(99), status.summary)
                if (built) port = svc.socksPort
            }
            if (port <= 0) delay(POLL_MS)
        }
        port
    }

    /** Startet benötigte Pluggable Transports und liefert Transport -> lokaler SOCKS-Port. */
    private fun startTransports(lines: List<BridgeLine>): Map<String, Int> {
        val needed = lines.map { it.transport }.filter { it != "vanilla" }.distinct()
        if (needed.isEmpty()) return emptyMap()
        val stateDir = File(context.filesDir, "pt_state").apply { mkdirs() }
        val ctrl = transports ?: Ipt.newController(stateDir.absolutePath, false, false, "ERROR", transportEvents)
            .also { transports = it }
        return needed.associateWith { transport ->
            val ipt = TorrcBuilder.iptTransport(transport)
            if (ipt == Ipt.Snowflake) {
                // Snowflake-Parameter stehen in der Bridge-Zeile (aus Moat) – an den Client übergeben.
                lines.first { it.transport == transport }.args.let { a ->
                    a["url"]?.let { ctrl.snowflakeBrokerUrl = it }
                    (a["fronts"] ?: a["front"])?.let { ctrl.snowflakeFrontDomains = it }
                    a["ice"]?.let { ctrl.snowflakeIceServers = it }
                    a["ampcache"]?.let { ctrl.snowflakeAmpCacheUrl = it }
                }
            }
            ctrl.start(ipt, "")
            runningTransports += ipt
            ctrl.port(ipt).toInt()
        }
    }

    /** Pausiert Tor (keine Verbindungen mehr, Circuits werden geschlossen); der Dienst bleibt gebunden. */
    private suspend fun stopLocked() {
        service?.let { svc ->
            // NonCancellable: auch beim Abbruch eines Starts muss Tor pausiert werden.
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { svc.torControlConnection?.setConf("DisableNetwork", "1") }
                    .onFailure { Log.w(TAG, "Tor ließ sich nicht pausieren", it) }
            }
        }
        transports?.let { ctrl -> runningTransports.forEach { runCatching { ctrl.stop(it) } } }
        runningTransports.clear()
    }

    private val transportEvents = object : OnTransportEvents {
        override fun connected(transport: String) {
            Log.i(TAG, "Transport verbunden: $transport")
        }

        override fun error(transport: String, e: Exception) {
            Log.w(TAG, "Transport-Fehler $transport", e)
        }

        // IPtProxy meldet hier das Ende einzelner Bridge-Verbindungen (z. B. nicht erreichbare
        // Bridges aus der Liste), nicht das Ende des Transports selbst.
        override fun stopped(transport: String, e: Exception?) {
            if (e != null) Log.d(TAG, "Bridge-Verbindung ($transport) beendet: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "Tor"
        private const val POLL_MS = 500L
        /** Snowflake braucht in schlechten Netzen teils über 2 Minuten. */
        private const val BOOTSTRAP_TIMEOUT_MS = 180_000L
    }
}
