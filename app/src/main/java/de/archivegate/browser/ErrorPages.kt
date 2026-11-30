package de.archivegate.browser

import android.net.Uri
import org.mozilla.geckoview.WebRequestError

/** Baut die URI der lokalen Fehlerseite (assets/error/error.html). */
object ErrorPages {

    private const val PAGE = "resource://android/assets/error/error.html"

    fun uriFor(failedUri: String?, error: WebRequestError): String {
        val (title, message, hint) = describe(error)
        return Uri.parse(PAGE).buildUpon()
            .appendQueryParameter("title", title)
            .appendQueryParameter("message", message)
            .appendQueryParameter("hint", hint)
            .appendQueryParameter("url", failedUri.orEmpty())
            .appendQueryParameter("code", "Kategorie ${error.category}, Code ${error.code}")
            .build()
            .toString()
    }

    private fun describe(e: WebRequestError): Triple<String, String, String> = when {
        e.category == WebRequestError.ERROR_CATEGORY_PROXY ->
            Triple(
                "Anonymisierung nicht erreichbar",
                "Die Verbindung über den gesicherten Weg ist fehlgeschlagen. Aus Sicherheitsgründen wird nicht auf die normale Verbindung ausgewichen.",
                "Prüfe die Netzwerkstufe in den Einstellungen.",
            )
        e.code == WebRequestError.ERROR_UNKNOWN_HOST ->
            Triple(
                "Adresse nicht gefunden",
                "Der Name konnte auch per DNS-over-HTTPS nicht aufgelöst werden.",
                "Die Domain ist eventuell aufgegeben. Unter „Domains“ siehst du die aktuell bestätigten Adressen.",
            )
        e.code == WebRequestError.ERROR_NET_TIMEOUT || e.code == WebRequestError.ERROR_NET_RESET ||
            e.code == WebRequestError.ERROR_CONNECTION_REFUSED || e.code == WebRequestError.ERROR_NET_INTERRUPT ->
            Triple(
                "Verbindung fehlgeschlagen",
                "Der Server antwortet nicht oder die Verbindung wurde unterbrochen.",
                "Das kann eine Sperre auf IP-Ebene sein. Probier eine andere bestätigte Domain oder (ab Modul 3) Tor.",
            )
        e.category == WebRequestError.ERROR_CATEGORY_SECURITY ->
            Triple(
                "Unsichere Verbindung blockiert",
                "Das Zertifikat der Seite ist ungültig. Das passiert bei Fake-Spiegeln oder manipulierten Netzen.",
                "Es gibt bewusst keine Möglichkeit, das zu übergehen.",
            )
        e.code == WebRequestError.ERROR_OFFLINE ->
            Triple("Keine Internetverbindung", "Das Gerät ist offline.", "")
        else ->
            Triple("Seite nicht erreichbar", "Die Seite konnte nicht geladen werden.", "")
    }
}
