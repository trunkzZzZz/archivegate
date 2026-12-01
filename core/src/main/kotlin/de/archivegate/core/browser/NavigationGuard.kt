package de.archivegate.core.browser

import java.net.URI

/**
 * Redirect-Blocker: verhindert, dass Seiten den Tab ohne Zutun des Nutzers auf eine fremde
 * Website umleiten (typisch für Werbe-Skripte auf Download-Seiten: Klick auf "Download" ->
 * Seite springt per Skript/Meta-Refresh zu einer Werbeseite).
 *
 * Erlaubt bleiben:
 *  - direkte Navigation (Adresszeile, Lesezeichen, App),
 *  - alles auf derselben Website (eTLD+1),
 *  - Navigation mit Nutzergeste (echter Klick auf einen Link),
 *  - HTTP-Weiterleitungen einer bereits erlaubten Navigation (Download-Server leiten oft
 *    auf andere Domains/CDNs weiter – das darf nicht brechen).
 */
object NavigationGuard {

    sealed interface Decision {
        data object Allow : Decision
        data class Block(val targetHost: String) : Decision
    }

    fun decide(
        currentUrl: String?,
        targetUrl: String,
        hasUserGesture: Boolean,
        isRedirect: Boolean,
        isDirectNavigation: Boolean,
    ): Decision {
        if (isDirectNavigation || hasUserGesture || isRedirect) return Decision.Allow
        val from = webHost(currentUrl) ?: return Decision.Allow // neuer Tab, about:blank, Fehlerseite …
        val to = webHost(targetUrl) ?: return Decision.Allow    // Schemata prüft AddressInput separat
        if (SiteKey.of(from) == SiteKey.of(to)) return Decision.Allow
        return Decision.Block(to)
    }

    private fun webHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return null
        return uri.host?.lowercase()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
    }
}

/**
 * Registrierbare Domain (eTLD+1) für den Vergleich "gleiche Website". Bewusst kompakt statt
 * kompletter Public-Suffix-List: abgedeckt sind die gängigen zweistufigen Länder-Suffixe.
 * Ein Fehler hier macht eine Weiterleitung höchstens fälschlich "fremd" (-> Rückfrage).
 */
object SiteKey {
    private val twoLevelSuffixes = setOf(
        "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "ltd.uk", "plc.uk",
        "com.au", "net.au", "org.au", "edu.au", "gov.au",
        "co.nz", "org.nz", "co.za", "org.za",
        "co.jp", "ne.jp", "or.jp", "ac.jp", "co.kr", "or.kr",
        "com.br", "net.br", "org.br", "com.mx", "com.ar", "com.co",
        "com.cn", "net.cn", "org.cn", "com.hk", "com.tw", "com.sg", "com.my",
        "co.in", "net.in", "org.in", "ac.in", "co.id", "or.id", "ac.id",
        "com.tr", "com.ua", "com.pl", "com.ru", "com.pk", "com.ng", "com.eg",
        "co.il", "ac.il", "co.th", "ac.th", "com.vn", "com.ph",
    )

    fun of(host: String): String {
        val h = host.lowercase().trimEnd('.')
        if (h.matches(Regex("""\d{1,3}(\.\d{1,3}){3}""")) || ':' in h) return h // IP-Adresse
        val labels = h.split('.')
        if (labels.size <= 2) return h
        val lastTwo = labels.takeLast(2).joinToString(".")
        return if (lastTwo in twoLevelSuffixes) labels.takeLast(3).joinToString(".") else lastTwo
    }
}
