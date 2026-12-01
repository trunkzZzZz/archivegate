package de.archivegate.core.settings

import java.net.URI

/** Prüft und normalisiert Eingaben aus dem Einstellungsbildschirm. */
object SettingsInput {

    sealed interface Result<out T> {
        data class Ok<T>(val value: T) : Result<T>
        data class Invalid(val reason: String) : Result<Nothing>
    }

    /**
     * Eigene DoH-Adresse: nur https (DNS-Anfragen sollen nicht im Klartext laufen), mit Host,
     * ohne Zugangsdaten. Ohne Pfad wird der übliche Pfad `/dns-query` ergänzt.
     */
    fun dohUrl(input: String): Result<String> {
        val text = input.trim()
        if (text.isEmpty()) return Result.Invalid("Bitte eine Adresse eingeben")
        val uri = runCatching { URI(text) }.getOrNull() ?: return Result.Invalid("Keine gültige Adresse")
        if (!uri.scheme.equals("https", ignoreCase = true)) return Result.Invalid("Nur https:// ist erlaubt")
        val host = uri.host ?: return Result.Invalid("Hostname fehlt")
        if (uri.rawUserInfo != null) return Result.Invalid("Zugangsdaten in der Adresse sind nicht erlaubt")
        val path = uri.rawPath.takeUnless { it.isNullOrEmpty() || it == "/" } ?: "/dns-query"
        val port = if (uri.port != -1) ":${uri.port}" else ""
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        return Result.Ok("https://${host.lowercase()}$port$path$query")
    }

    private val onionV3 = Regex("""[a-z2-7]{56}\.onion""")

    /**
     * Onion-Adresse (v3, 56 Zeichen). Akzeptiert auch eingefügte URLs mit Schema/Pfad und
     * liefert nur den Host. Leere Eingabe = Adresse entfernen.
     */
    fun onionAddress(input: String): Result<String> {
        val text = input.trim().lowercase()
        if (text.isEmpty()) return Result.Ok("")
        val host = text.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore(':').trimEnd('.')
        return when {
            onionV3.matches(host) -> Result.Ok(host)
            host.endsWith(".onion") && host.length == 22 ->
                Result.Invalid("Veraltete v2-Onion-Adresse – das Tor-Netz unterstützt sie nicht mehr")
            host.endsWith(".onion") -> Result.Invalid("Onion-Adressen (v3) haben 56 Zeichen vor .onion")
            else -> Result.Invalid("Keine .onion-Adresse")
        }
    }
}
