package de.archivegate.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.GeckoSession

/** Letzter Ladefehler eines Tabs – Grundlage für den Stufen-Fallback in Modul 3. */
data class LoadError(val uri: String, val category: Int, val code: Int)

data class TabState(
    val url: String = "",
    val title: String = "",
    val progress: Int = 0,
    val isLoading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    /** null = unbekannt/keine Seite, true = TLS gültig, false = unverschlüsselt/fehlerhaft. */
    val isSecure: Boolean? = null,
    val lastError: LoadError? = null,
    /** Von uBlock Origin auf dieser Seite blockierte Anfragen (Badge-Text der Erweiterung). */
    val blockedCount: String = "",
)

/**
 * Art der GeckoSession eines Tabs. Ein Tab wechselt die Art, wenn er zwischen Archiv-Domains und
 * anderen Seiten navigiert – so landen Archiv-Cookies nie bei anderen Seiten und umgekehrt.
 */
enum class SessionKind {
    /** Privat: nur im Arbeitsspeicher. */
    PRIVATE,
    /** Archiv-Domains bei privatem Modus: eigener, dauerhafter Cookie-Speicher (Captcha-Prüfung merken). */
    ARCHIVE,
    /** Privater Modus aus: normaler, dauerhafter Speicher. */
    WEB,
}

class BrowserTab(
    val id: Long,
    session: GeckoSession,
    /** Privater Modus aus Nutzersicht (kein Verlauf, Daten beim Beenden löschen). */
    val isPrivate: Boolean,
    kind: SessionKind,
) {
    /** Art der aktuellen Session; ändert sich nur zusammen mit [session]. */
    var kind: SessionKind = kind
        internal set

    private val _session = MutableStateFlow(session)
    /** Kann nach einem Content-Crash ersetzt werden – die UI bindet dann neu. */
    val session: StateFlow<GeckoSession> = _session.asStateFlow()

    private val _state = MutableStateFlow(TabState())
    val state: StateFlow<TabState> = _state.asStateFlow()

    internal fun replaceSession(newSession: GeckoSession) {
        _session.value = newSession
    }

    internal fun update(transform: (TabState) -> TabState) = _state.update(transform)

    val displayTitle: String
        get() = state.value.title.ifBlank { state.value.url.ifBlank { "Neuer Tab" } }
}
