package de.archivegate.browser

import android.net.Uri
import android.util.Log
import androidx.annotation.MainThread
import de.archivegate.core.block.BlockSignatures
import de.archivegate.core.browser.AddressInput
import de.archivegate.core.browser.NavigationGuard
import de.archivegate.core.net.FailureKind
import de.archivegate.core.net.FallbackDecision
import de.archivegate.core.net.NetworkTier
import de.archivegate.core.model.Trust
import de.archivegate.net.NetStatus
import de.archivegate.net.NetworkController
import de.archivegate.data.db.DomainDao
import de.archivegate.data.db.HistoryDao
import de.archivegate.data.db.HistoryEntity
import de.archivegate.data.settings.SettingsRepository
import de.archivegate.di.ApplicationScope
import de.archivegate.downloads.DownloadController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Verwaltet Tabs und ihre GeckoSessions. Singleton, damit Tabs eine Activity-Neuerstellung
 * (Rotation, Dark-Mode-Wechsel) überleben. Alle Methoden laufen auf dem Main-Thread.
 */
@Singleton
class TabManager @Inject constructor(
    private val runtimeProvider: GeckoRuntimeProvider,
    private val gate: GateExtension,
    private val blocker: BlockerExtension,
    private val blocks: NavigationBlocks,
    private val prompts: PromptController,
    private val downloads: DownloadController,
    private val settings: SettingsRepository,
    private val historyDao: HistoryDao,
    private val network: NetworkController,
    private val blockSignatures: BlockSignatures,
    domainDao: DomainDao,
    @ApplicationScope private val scope: CoroutineScope,
) {
    /** Bekannte Archiv-Domains (ohne Betrugsdomains) – entscheidet über den Archiv-Cookie-Speicher. */
    private val archiveHosts: StateFlow<Set<String>> = domainDao.observeAll()
        .map { all -> all.filter { it.trust != Trust.FRAUDULENT }.map { it.host }.toSet() }
        .stateIn(scope, SharingStarted.Eagerly, emptySet())

    private val rememberArchiveCheck: StateFlow<Boolean> = settings.settings.map { it.rememberArchiveCheck }
        .stateIn(scope, SharingStarted.Eagerly, true)

    private val _tabs = MutableStateFlow<List<BrowserTab>>(emptyList())
    val tabs: StateFlow<List<BrowserTab>> = _tabs.asStateFlow()

    private val _activeId = MutableStateFlow<Long?>(null)
    val activeTab: StateFlow<BrowserTab?> = combine(_tabs, _activeId) { tabs, id -> tabs.firstOrNull { it.id == id } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** Gecachter Wert für synchrone Aufrufer (z. B. Activity.onDestroy). */
    val privateMode: StateFlow<Boolean> = settings.settings.map { it.privateMode }
        .stateIn(scope, SharingStarted.Eagerly, true)

    private val prepareLock = Mutex()
    private var prepared = false
    private var nextId = 1L

    /**
     * Startet Runtime und Gate-Erweiterung und wartet, bis die Erweiterung eine Route
     * bestätigt hat. Vorher blockiert sie alle Anfragen (fail-closed) – ohne dieses Warten
     * würde die erste Seite mit einem Fehler enden.
     */
    suspend fun prepare() = prepareLock.withLock {
        if (prepared) return@withLock
        val runtime = runtimeProvider.get()
        val s = settings.settings.first()
        if (s.storageLayout < STORAGE_LAYOUT) {
            // Einmalig nach dem Update: Daten aus der Zeit vor den getrennten Speichern entfernen.
            runtime.storageController.clearData(StorageController.ClearFlags.ALL)
            settings.setStorageLayout(STORAGE_LAYOUT)
        } else if (s.privateMode) {
            // Reste aus einer abgebrochenen Sitzung (z. B. Prozess-Tod) entfernen.
            clearPrivateLeftovers(s.rememberArchiveCheck)
        }
        gate.install() // Die Route setzt ausschließlich der NetworkController.
        blocker.newTabHandler = ::extensionTab
        blocker.install()
        val confirmed = withTimeoutOrNull(ROUTE_TIMEOUT_MS) { gate.appliedRoute.first { it != null } }
        if (confirmed == null) Log.w(TAG, "Gate-Erweiterung hat die Route nicht bestätigt – Anfragen bleiben blockiert")
        prepared = true
    }

    /**
     * Wartet vor dem Laden, bis die Netzwerkstufe bereit ist (z. B. Tor-Bootstrap).
     * Scheitert sie, wird trotzdem geladen – der Kill-Switch blockiert dann sichtbar mit Fehlerseite.
     */
    private suspend fun awaitNetwork() {
        network.awaitReady()
        // Die neue Route muss in der Erweiterung angekommen sein, bevor die Seite lädt.
        withTimeoutOrNull(ROUTE_TIMEOUT_MS) { gate.appliedRoute.first { it == expectedRoute() } }
    }

    private fun expectedRoute(): String {
        val s = network.state.value
        return when {
            s.status != NetStatus.READY && s.tier.anonymizing -> "block"
            s.tier == NetworkTier.TOR -> "socks"
            else -> "direct"
        }
    }

    /** Ladefehler an die Fallback-Logik melden; bei Stufenwechsel die Seite neu laden. */
    private fun reportLoadFailure(tabId: Long, uri: String, kind: FailureKind) {
        val host = runCatching { Uri.parse(uri).host }.getOrNull() ?: return
        scope.launch(Dispatchers.Main.immediate) {
            val decision = network.reportFailure(host, kind)
            if (decision is FallbackDecision.SwitchTo && network.awaitReady()) {
                awaitNetwork()
                tab(tabId)?.session?.value?.loadUri(uri)
            }
        }
    }

    /** Wie [open], aber unabhängig vom Lebenszyklus des Aufrufers (z. B. ViewModel eines anderen Screens). */
    fun launchOpen(url: String, newTab: Boolean = false) {
        scope.launch(Dispatchers.Main.immediate) { open(url, newTab) }
    }

    /** Lädt eine Eingabe/URL im aktiven Tab (oder einem neuen). */
    suspend fun open(url: String, newTab: Boolean = false) {
        prepare()
        awaitNetwork()
        // Synchron ermitteln: activeTab (StateFlow) hinkt direkt nach newTab() noch hinterher.
        val current = if (newTab) null else currentTab()
        if (current == null) newTab(url = url) else current.session.value.loadUri(url)
    }

    /** Neuer Tab; mit [url] wird diese direkt in der neuen Session geladen. */
    @MainThread
    suspend fun newTab(select: Boolean = true, url: String? = null): BrowserTab {
        prepare()
        val private = settings.settings.first().privateMode
        val id = nextId++
        val kind = kindFor(url, private)
        val session = createSession(id, kind).also { it.open(runtimeProvider.get()) }
        val tab = addTab(BrowserTab(id, session, private, kind), select)
        url?.let(session::loadUri)
        return tab
    }

    /**
     * Passende Session-Art für eine Adresse: Archiv-Domains bekommen im privaten Modus (falls
     * "Prüfung merken" an ist) einen eigenen dauerhaften Speicher, alles andere bleibt privat.
     */
    private fun kindFor(url: String?, private: Boolean): SessionKind = when {
        !private -> SessionKind.WEB
        rememberArchiveCheck.value && url != null && isArchiveUrl(url) -> SessionKind.ARCHIVE
        else -> SessionKind.PRIVATE
    }

    private fun isArchiveUrl(url: String): Boolean {
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull() ?: return false
        return archiveHosts.value.any { host == it || host.endsWith(".$it") }
    }

    /**
     * Tab wechselt zwischen Archiv- und anderer Seite: neue Session der passenden Art, dort laden.
     * Der Zurück-Verlauf beginnt dabei neu (Sessions teilen keinen Verlauf).
     */
    @MainThread
    private fun switchSession(tabId: Long, kind: SessionKind, uri: String) {
        val t = tab(tabId) ?: return
        val old = t.session.value
        val fresh = createSession(tabId, kind).also { it.open(runtimeProvider.get()) }
        t.kind = kind
        t.replaceSession(fresh)
        if (_activeId.value == tabId) {
            fresh.setActive(true)
            runtimeProvider.get().webExtensionController.setTabActive(fresh, true)
        }
        fresh.loadUri(uri)
        old.close()
        Log.i(TAG, "Tab $tabId: Speicher gewechselt zu $kind")
    }

    /**
     * Daten des privaten Modus entfernen. Mit "Prüfung merken" bleibt der Archiv-Speicher
     * (bestandene DDoS-Guard-Prüfung) erhalten; private Sessions liegen ohnehin nur im Speicher.
     */
    private fun clearPrivateLeftovers(keepArchive: Boolean) {
        val storage = runtimeProvider.get().storageController
        if (keepArchive) {
            storage.clearDataForSessionContext(CONTEXT_WEB)
            storage.clearData(StorageController.ClearFlags.ALL_CACHES)
        } else {
            storage.clearData(StorageController.ClearFlags.ALL)
        }
    }

    /** "Prüfung merken" ausgeschaltet: gespeicherte Archiv-Cookies sofort verwerfen. */
    @MainThread
    fun forgetArchiveCheck() {
        if (prepared) runtimeProvider.get().storageController.clearDataForSessionContext(CONTEXT_ARCHIVE)
    }

    /**
     * Tab für uBlock Origin (Dashboard, Links aus dem Popup). Ohne [url] bleibt die Session
     * ungeöffnet – Gecko öffnet sie bei `tabs.create` selbst und lädt die Adresse.
     */
    @MainThread
    private fun extensionTab(url: String?): GeckoSession {
        val private = privateMode.value
        val id = nextId++
        val kind = kindFor(url, private)
        val session = createSession(id, kind)
        if (url != null) session.open(runtimeProvider.get())
        addTab(BrowserTab(id, session, private, kind), select = true)
        url?.let(session::loadUri)
        return session
    }

    private fun currentTab(): BrowserTab? = _activeId.value?.let { id -> _tabs.value.firstOrNull { it.id == id } }

    @MainThread
    fun select(id: Long) {
        if (_tabs.value.any { it.id == id }) {
            _activeId.value = id
            val extensions = runtimeProvider.get().webExtensionController
            _tabs.value.forEach {
                val active = it.id == id
                it.session.value.setActive(active)
                // uBO-Popup bezieht sich auf den "aktiven Tab" der WebExtension-API.
                extensions.setTabActive(it.session.value, active)
            }
        }
    }

    @MainThread
    fun close(id: Long) {
        val tab = _tabs.value.firstOrNull { it.id == id } ?: return
        prompts.dismissFor(id)
        tab.session.value.close()
        val remaining = _tabs.value - tab
        _tabs.value = remaining
        if (_activeId.value == id) _activeId.value = remaining.lastOrNull()?.id
    }

    /** Alle Tabs schließen und – im privaten Modus – Websitedaten löschen. */
    @MainThread
    fun closeAll(clearData: Boolean) {
        _tabs.value.forEach { prompts.dismissFor(it.id); it.session.value.close() }
        _tabs.value = emptyList()
        _activeId.value = null
        if (clearData && prepared) clearPrivateLeftovers(rememberArchiveCheck.value)
    }

    /**
     * Daten löschen (Einstellungen). Websitedaten = Cookies, Web-Speicher, Anmeldesitzungen,
     * Berechtigungen; Daten von uBlock Origin (Listen, Ausnahmen) bleiben erhalten.
     */
    @MainThread
    suspend fun clearData(cache: Boolean, siteData: Boolean, history: Boolean) {
        var flags = 0L
        if (cache) flags = flags or StorageController.ClearFlags.ALL_CACHES
        if (siteData) flags = flags or StorageController.ClearFlags.SITE_DATA
        if (flags != 0L) runtimeProvider.get().storageController.clearData(flags).await()
        if (history) {
            historyDao.clear()
            // Auch den Zurück/Vor-Verlauf offener Tabs verwerfen.
            _tabs.value.forEach { it.session.value.purgeHistory() }
        }
    }

    /** uBO-Dashboard (Filterlisten, Ausnahmen) als Tab öffnen; startet bei Bedarf Browser und Erweiterung. */
    suspend fun openBlockerDashboard(): Boolean {
        prepare()
        withTimeoutOrNull(ROUTE_TIMEOUT_MS) { blocker.ready.first { it } } ?: return false
        blocker.openDashboard()
        return true
    }

    private fun addTab(tab: BrowserTab, select: Boolean): BrowserTab {
        _tabs.value = _tabs.value + tab
        if (select || _activeId.value == null) select(tab.id)
        return tab
    }

    private fun createSession(tabId: Long, kind: SessionKind): GeckoSession {
        val builder = GeckoSessionSettings.Builder()
            .usePrivateMode(kind == SessionKind.PRIVATE)
            .useTrackingProtection(true)
            .suspendMediaWhenInactive(true)
        when (kind) {
            SessionKind.ARCHIVE -> builder.contextId(CONTEXT_ARCHIVE)
            SessionKind.WEB -> builder.contextId(CONTEXT_WEB)
            SessionKind.PRIVATE -> Unit
        }
        val session = GeckoSession(builder.build())
        session.navigationDelegate = navigationDelegate(tabId)
        session.progressDelegate = progressDelegate(tabId)
        session.contentDelegate = contentDelegate(tabId)
        session.promptDelegate = prompts.delegateFor(tabId)
        blocker.attach(session) { badge -> tab(tabId)?.update { it.copy(blockedCount = badge) } }
        return session
    }

    private fun tab(id: Long): BrowserTab? = _tabs.value.firstOrNull { it.id == id }

    private fun navigationDelegate(tabId: Long) = object : GeckoSession.NavigationDelegate {
        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean,
        ) {
            val t = tab(tabId) ?: return
            val location = url.orEmpty()
            // TLS-Status erst bei echtem Seitenwechsel zurücksetzen – ein Download startet zwar
            // eine Ladeoperation (onPageStart), wechselt aber nicht die Seite.
            t.update {
                when {
                    location.startsWith(ERROR_PAGE_PREFIX) -> it
                    location != it.url -> it.copy(url = location, isSecure = null)
                    else -> it
                }
            }
            if (!t.isPrivate && (location.startsWith("https://") || location.startsWith("http://"))) {
                scope.launch { historyDao.insert(HistoryEntity(url = location, title = "", visitedAt = System.currentTimeMillis())) }
            }
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            tab(tabId)?.update { it.copy(canGoBack = canGoBack) }
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            tab(tabId)?.update { it.copy(canGoForward = canGoForward) }
        }

        override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
            // intent:, market:, mailto:, file: … nie an andere Apps oder das Dateisystem durchreichen.
            val allowed = AddressInput.isAllowedScheme(request.uri)
            if (!allowed) Log.i(TAG, "Schema blockiert: ${request.uri.take(80)}")
            // Provider leitet auf eine Sperrseite um (z. B. CUII-Hinweis): nicht anzeigen, sondern
            // als Sperre melden – der NetworkController wechselt ggf. die Stufe und lädt neu.
            val target = runCatching { Uri.parse(request.uri).host }.getOrNull()
            val origin = request.triggerUri ?: tab(tabId)?.state?.value?.url
            if (target != null && origin != null && blockSignatures.blockPageHosts.any { target == it || target.endsWith(".$it") }) {
                Log.i(TAG, "Weiterleitung auf Sperrseite $target abgefangen")
                reportLoadFailure(tabId, origin, FailureKind.BLOCK_PAGE)
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }
            if (!allowed) return GeckoResult.fromValue(AllowOrDeny.DENY)
            // Redirect-Blocker: Skript-/Meta-Umleitungen auf fremde Websites ohne Nutzergeste.
            val guard = NavigationGuard.decide(
                currentUrl = tab(tabId)?.state?.value?.url,
                targetUrl = request.uri,
                hasUserGesture = request.hasUserGesture,
                isRedirect = request.isRedirect,
                isDirectNavigation = request.isDirectNavigation,
            )
            if (guard is NavigationGuard.Decision.Block) {
                Log.i(TAG, "Weiterleitung blockiert: ${guard.targetHost}")
                blocks.report(BlockedNavigation(request.uri, guard.targetHost, BlockedNavigation.Kind.REDIRECT))
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }
            // Wechsel zwischen Archiv- und anderer Seite: in einer Session der passenden Art laden,
            // damit Archiv-Cookies (bestandene Prüfung) dauerhaft und getrennt bleiben.
            val t = tab(tabId)
            if (t != null && request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT &&
                (request.uri.startsWith("http://") || request.uri.startsWith("https://"))
            ) {
                val wanted = kindFor(request.uri, t.isPrivate)
                if (wanted != t.kind) {
                    // Nach dem Delegate-Aufruf wechseln – nicht die Session schließen, die gerade fragt.
                    scope.launch(Dispatchers.Main) { switchSession(tabId, wanted, request.uri) }
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
            }
            return GeckoResult.fromValue(AllowOrDeny.ALLOW)
        }

        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> {
            // Geckos Pop-up-Blocker lässt hier nur Fenster nach einer Nutzergeste durch.
            // Die neue Session darf noch nicht geöffnet sein – Gecko übernimmt das.
            val parent = tab(tabId)
            val private = parent?.isPrivate ?: true
            val id = nextId++
            val kind = kindFor(uri, private)
            val newSession = createSession(id, kind)
            addTab(BrowserTab(id, newSession, private, kind), select = true)
            return GeckoResult.fromValue(newSession)
        }

        override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String> {
            tab(tabId)?.update { it.copy(lastError = LoadError(uri.orEmpty(), error.category, error.code), isLoading = false) }
            Log.i(TAG, "Ladefehler ${error.category}/${error.code}: $uri")
            uri?.let { reportLoadFailure(tabId, it, failureKind(error)) }
            return GeckoResult.fromValue(ErrorPages.uriFor(uri, error))
        }
    }

    private fun failureKind(e: WebRequestError): FailureKind = when {
        e.category == WebRequestError.ERROR_CATEGORY_PROXY -> FailureKind.PROXY
        e.category == WebRequestError.ERROR_CATEGORY_SECURITY -> FailureKind.TLS
        e.code == WebRequestError.ERROR_UNKNOWN_HOST -> FailureKind.DNS_NOT_FOUND
        e.code == WebRequestError.ERROR_NET_TIMEOUT -> FailureKind.TIMEOUT
        e.code == WebRequestError.ERROR_NET_RESET || e.code == WebRequestError.ERROR_NET_INTERRUPT -> FailureKind.CONNECTION_RESET
        e.code == WebRequestError.ERROR_CONNECTION_REFUSED -> FailureKind.CONNECTION_REFUSED
        else -> FailureKind.OTHER
    }

    private fun progressDelegate(tabId: Long) = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) {
            if (url.startsWith(ERROR_PAGE_PREFIX)) return
            tab(tabId)?.update { it.copy(isLoading = true, progress = 0, lastError = null) }
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            tab(tabId)?.update { it.copy(isLoading = false, progress = 100) }
        }

        override fun onProgressChange(session: GeckoSession, progress: Int) {
            tab(tabId)?.update { it.copy(progress = progress) }
        }

        override fun onSecurityChange(session: GeckoSession, info: GeckoSession.ProgressDelegate.SecurityInformation) {
            if (info.origin?.startsWith("resource://") == true) return
            tab(tabId)?.update { it.copy(isSecure = info.isSecure) }
        }
    }

    private fun contentDelegate(tabId: Long) = object : GeckoSession.ContentDelegate {
        override fun onTitleChange(session: GeckoSession, title: String?) {
            val t = tab(tabId) ?: return
            t.update { it.copy(title = title.orEmpty()) }
            val url = t.state.value.url
            if (!t.isPrivate && !title.isNullOrBlank() && url.startsWith("http")) {
                scope.launch { historyDao.updateLatestTitle(url, title) }
            }
        }

        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            downloads.onExternalResponse(response)
        }

        override fun onCloseRequest(session: GeckoSession) = close(tabId)

        override fun onCrash(session: GeckoSession) = recover(tabId)

        override fun onKill(session: GeckoSession) = recover(tabId)
    }

    /** Content-Prozess abgestürzt/beendet: neue Session, letzte URL neu laden. */
    private fun recover(tabId: Long) {
        val t = tab(tabId) ?: return
        Log.w(TAG, "Content-Prozess für Tab $tabId verloren – stelle wieder her")
        val fresh = createSession(tabId, t.kind).also { it.open(runtimeProvider.get()) }
        t.replaceSession(fresh)
        t.state.value.url.takeIf { it.startsWith("http") }?.let(fresh::loadUri)
    }

    companion object {
        private const val TAG = "Tabs"
        private const val ROUTE_TIMEOUT_MS = 5_000L
        /** Cookie-Speicher für Archiv-Domains (bestandene DDoS-Guard-Prüfung). */
        const val CONTEXT_ARCHIVE = "archive"
        /** Dauerhafter Speicher bei ausgeschaltetem privatem Modus. */
        const val CONTEXT_WEB = "web"
        /** Aktuelle Speicher-Aufteilung; höher = einmalige Bereinigung alter Daten beim Start. */
        private const val STORAGE_LAYOUT = 1
        private const val ERROR_PAGE_PREFIX = "resource://android/assets/error/"
    }
}
