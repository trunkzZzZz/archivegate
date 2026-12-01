package de.archivegate.browser

import android.util.Log
import androidx.annotation.MainThread
import de.archivegate.data.settings.SettingsRepository
import de.archivegate.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Gebündeltes uBlock Origin (assets/extensions/ublock, erzeugt vom Gradle-Task prepareUblock).
 *
 * - An/Aus folgt der Einstellung `blockerEnabled`.
 * - Badge-Text pro Tab = blockierte Anfragen der aktuellen Seite.
 * - Das uBO-Popup (Ein/Aus pro Website = Whitelist, Zähler, Pop-up-Blocker-Schalter) wird als
 *   eigene GeckoSession bereitgestellt; die UI zeigt sie in einem Bottom Sheet.
 */
@Singleton
class BlockerExtension @Inject constructor(
    private val runtimeProvider: GeckoRuntimeProvider,
    private val settings: SettingsRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private var extension: WebExtension? = null
    private var installed = false
    /** Sessions, die vor Abschluss der Installation entstanden sind. */
    private val pending = mutableListOf<Pair<GeckoSession, (String) -> Unit>>()

    /**
     * Neuer Tab für die Erweiterung – setzt der TabManager. Ohne URL: ungeöffnete Session für
     * `tabs.create` (Gecko öffnet und lädt selbst). Mit URL: Tab öffnen und die URL laden.
     */
    var newTabHandler: ((url: String?) -> GeckoSession)? = null

    private val _popup = MutableStateFlow<GeckoSession?>(null)
    /** Offenes uBO-Popup, oder null. */
    val popup: StateFlow<GeckoSession?> = _popup.asStateFlow()

    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    @MainThread
    fun install() {
        if (installed) return
        installed = true
        val controller = runtimeProvider.get().webExtensionController
        controller.ensureBuiltIn(URI, ID).then { ext ->
            // Ohne Freigabe für private Tabs (Standardmodus der App) würde uBO dort nichts blockieren.
            controller.setAllowedInPrivateBrowsing(requireNotNull(ext), true)
        }.accept(
            { ext -> ext?.let(::onInstalled) },
            { e -> Log.e(TAG, "uBlock Origin konnte nicht geladen werden", e) },
        )
    }

    private fun onInstalled(ext: WebExtension) {
        extension = ext
        ext.setActionDelegate(actionDelegate)
        ext.tabDelegate = tabDelegate
        pending.forEach { (session, onBadge) -> attachNow(ext, session, onBadge) }
        pending.clear()
        _ready.value = true
        Log.i(TAG, "uBlock Origin aktiv: ${ext.metaData.version}")
        observeEnabled(ext)
    }

    /** An/Aus-Schalter aus den Einstellungen anwenden. */
    private fun observeEnabled(initial: WebExtension) {
        scope.launch(Dispatchers.Main) {
            settings.settings.map { it.blockerEnabled }.distinctUntilChanged().collect { enabled ->
                val ext = extension ?: initial
                if (ext.metaData.enabled == enabled) return@collect
                val controller = runtimeProvider.get().webExtensionController
                val result = if (enabled) controller.enable(ext, WebExtensionController.EnableSource.USER)
                else controller.disable(ext, WebExtensionController.EnableSource.USER)
                result.accept(
                    { updated -> updated?.let { extension = it; Log.i(TAG, "Blocker ${if (enabled) "an" else "aus"}") } },
                    { e -> Log.e(TAG, "Blocker umschalten fehlgeschlagen", e) },
                )
            }
        }
    }

    /** Badge (blockierte Anfragen) einer Tab-Session beobachten. */
    @MainThread
    fun attach(session: GeckoSession, onBadge: (String) -> Unit) {
        val ext = extension
        if (ext == null) pending += session to onBadge else attachNow(ext, session, onBadge)
    }

    private fun attachNow(ext: WebExtension, session: GeckoSession, onBadge: (String) -> Unit) {
        session.webExtensionController.setActionDelegate(ext, object : WebExtension.ActionDelegate {
            override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
                onBadge(action.badgeText.orEmpty())
            }
        })
    }

    /** uBO-Popup für den aktiven Tab öffnen. */
    @MainThread
    fun openPopup() {
        // Ein Klick auf die Browser-Action löst onTogglePopup aus.
        lastAction?.click() ?: Log.w(TAG, "uBO-Popup noch nicht verfügbar")
    }

    @MainThread
    fun closePopup() {
        _popup.value?.close()
        _popup.value = null
    }

    /** Einstellungsseite von uBO (Filterlisten, Whitelist, Update jetzt) im neuen Tab. */
    @MainThread
    fun openDashboard() {
        val url = extension?.metaData?.optionsPageUrl ?: return
        newTabHandler?.invoke(url)
    }

    private var lastAction: WebExtension.Action? = null

    private val actionDelegate = object : WebExtension.ActionDelegate {
        override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
            // Standard-Action (ohne Session) merken – darüber wird das Popup geöffnet.
            if (session == null) lastAction = action
        }

        override fun onTogglePopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession> =
            GeckoResult.fromValue(showPopup())

        override fun onOpenPopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession> =
            GeckoResult.fromValue(showPopup())
    }

    private fun showPopup(): GeckoSession {
        closePopup()
        val session = GeckoSession().apply {
            contentDelegate = object : GeckoSession.ContentDelegate {
                // uBO schließt das Popup selbst (window.close) z. B. nach "Dashboard öffnen".
                override fun onCloseRequest(session: GeckoSession) = closePopup()
            }
            // Anders als bei onNewSession muss die Popup-Session bereits geöffnet sein,
            // sonst lädt GeckoView die Popup-Seite nicht (Gerätetest: leeres Sheet).
            open(runtimeProvider.get())
        }
        _popup.value = session
        return session
    }

    private val tabDelegate = object : WebExtension.TabDelegate {
        override fun onNewTab(extension: WebExtension, details: WebExtension.CreateTabDetails): GeckoResult<GeckoSession>? {
            closePopup()
            val session = newTabHandler?.invoke(null) ?: return null
            return GeckoResult.fromValue(session)
        }

        override fun onOpenOptionsPage(extension: WebExtension) {
            closePopup()
            openDashboard()
        }
    }

    companion object {
        private const val TAG = "Blocker"
        const val ID = "uBlock0@raymondhill.net"
        const val URI = "resource://android/assets/extensions/ublock/"
    }
}
