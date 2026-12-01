package de.archivegate.browser

import android.util.Log
import androidx.annotation.MainThread
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension
import javax.inject.Inject
import javax.inject.Singleton

/** Netzwerkroute, die die Gate-Erweiterung für jede Anfrage anwendet. */
sealed interface BrowserRoute {
    data object Direct : BrowserRoute
    data class Socks(val host: String, val port: Int) : BrowserRoute
    /** Kill-Switch: alles blockieren. */
    data class Block(val reason: String) : BrowserRoute
}

sealed interface GateEvent {
    data object Ready : GateEvent
    data class RouteApplied(val route: String) : GateEvent
    data class Blocked(val url: String, val reason: String) : GateEvent
    data class ProxyError(val message: String) : GateEvent
}

/**
 * Brücke zur gebündelten Gate-Erweiterung (assets/extensions/gate).
 * Die Erweiterung blockiert alles, bis sie eine Route von hier erhalten hat (fail-closed).
 */
@Singleton
class GateExtension @Inject constructor(
    private val runtimeProvider: GeckoRuntimeProvider,
) {
    private var port: WebExtension.Port? = null
    private var desired: BrowserRoute = BrowserRoute.Direct
    private var seq = 0
    private var installed = false

    private val _applied = MutableStateFlow<String?>(null)
    /** Zuletzt von der Erweiterung bestätigte Route (null = noch keine). */
    val appliedRoute: StateFlow<String?> = _applied.asStateFlow()

    private val _events = MutableSharedFlow<GateEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<GateEvent> = _events.asSharedFlow()

    @MainThread
    fun install() {
        if (installed) return
        installed = true
        val controller = runtimeProvider.get().webExtensionController
        controller.ensureBuiltIn(URI, ID).then { ext ->
            requireNotNull(ext)
            ext.setMessageDelegate(messageDelegate, NATIVE_APP)
            // Gilt auch für private Tabs – ohne das wäre der Kill-Switch dort wirkungslos.
            controller.setAllowedInPrivateBrowsing(ext, true)
        }.accept(
            { ext -> ext?.setMessageDelegate(messageDelegate, NATIVE_APP); Log.i(TAG, "Gate-Erweiterung aktiv: ${ext?.id}") },
            { e -> Log.e(TAG, "Gate-Erweiterung konnte nicht geladen werden", e) },
        )
    }

    @MainThread
    fun setRoute(route: BrowserRoute) {
        desired = route
        send()
    }

    private fun send() {
        val p = port ?: return
        val routeJson = when (val r = desired) {
            BrowserRoute.Direct -> JSONObject().put("type", "direct")
            is BrowserRoute.Socks -> JSONObject().put("type", "socks").put("host", r.host).put("port", r.port)
            is BrowserRoute.Block -> JSONObject().put("type", "block").put("reason", r.reason)
        }
        p.postMessage(JSONObject().put("type", "setRoute").put("seq", ++seq).put("route", routeJson))
    }

    private val portDelegate = object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, port: WebExtension.Port) {
            val json = message as? JSONObject ?: return
            val event = when (json.optString("type")) {
                "ready" -> GateEvent.Ready.also { send() }
                "routeApplied" -> GateEvent.RouteApplied(json.optString("route")).also { _applied.value = it.route }
                "blocked" -> GateEvent.Blocked(json.optString("url"), json.optString("reason"))
                "proxyError" -> GateEvent.ProxyError(json.optString("message"))
                "webrtc" -> null.also { Log.i(TAG, "WebRTC gesperrt: ${json.optString("result")}") }
                else -> null
            }
            event?.let { Log.d(TAG, it.toString()); _events.tryEmit(it) }
        }

        override fun onDisconnect(port: WebExtension.Port) {
            if (this@GateExtension.port === port) {
                this@GateExtension.port = null
                _applied.value = null
            }
        }
    }

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onConnect(port: WebExtension.Port) {
            this@GateExtension.port = port
            port.setDelegate(portDelegate)
            send()
        }

        override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? = null
    }

    companion object {
        private const val TAG = "GateExtension"
        const val ID = "gate@archivegate.de"
        const val URI = "resource://android/assets/extensions/gate/"
        const val NATIVE_APP = "archivegate"
    }
}
