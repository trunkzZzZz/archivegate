package de.archivegate.core.browser

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Interpretiert Eingaben in der Adresszeile:
 *  - vollständige URL -> unverändert (nur http/https)
 *  - "domain.tld/pfad" -> https://
 *  - alles andere -> Suche auf der bevorzugten Anna's-Archive-Domain
 */
object AddressInput {

    private val hostLike = Regex("""^[a-z0-9-]+(\.[a-z0-9-]+)+(:\d+)?(/.*)?$""", RegexOption.IGNORE_CASE)

    fun resolve(input: String, searchHost: String?): String? {
        val text = input.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("http://", true) || text.startsWith("https://", true)) {
            return text.toHttpUrlOrNull()?.toString()
        }
        if (!text.contains(' ') && hostLike.matches(text)) {
            val scheme = if (text.substringBefore('/').endsWith(".onion")) "http" else "https"
            return "$scheme://$text".toHttpUrlOrNull()?.toString()
        }
        val host = searchHost ?: return null
        val scheme = if (host.endsWith(".onion")) "http" else "https"
        return "$scheme://$host/search?q=" + URLEncoder.encode(text, Charsets.UTF_8)
    }

    /** Nur Schemata, die der Browser selbst laden darf. Alles andere (intent:, mailto:, …) wird verworfen. */
    fun isAllowedScheme(uri: String): Boolean {
        val scheme = uri.substringBefore(':', "").lowercase()
        return scheme in setOf("http", "https", "about", "data", "blob", "resource", "moz-extension")
    }
}

/** Ermittelt einen sicheren Dateinamen für Downloads. */
object DownloadNames {

    private val extended = Regex("""filename\*\s*=\s*([^']*)'[^']*'([^;]+)""", RegexOption.IGNORE_CASE)
    private val plain = Regex("""filename\s*=\s*("([^"]*)"|[^;]+)""", RegexOption.IGNORE_CASE)
    private val forbidden = Regex("""[\\/:*?"<>|\u0000-\u001F]""")

    fun fromResponse(url: String, contentDisposition: String?, mimeType: String?, extensionForMime: (String) -> String? = { null }): String {
        val fromHeader = contentDisposition?.let(::parseContentDisposition)
        val fromUrl = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull { it.isNotBlank() }
        var name = sanitize(fromHeader ?: fromUrl ?: "download")
        if (!name.contains('.') && mimeType != null) {
            extensionForMime(mimeType)?.let { name = "$name.$it" }
        }
        return name
    }

    fun parseContentDisposition(header: String): String? {
        extended.find(header)?.let { m ->
            val charset = m.groupValues[1].ifBlank { "UTF-8" }
            return runCatching { URLDecoder.decode(m.groupValues[2].trim(), charset) }.getOrNull()
        }
        plain.find(header)?.let { m ->
            return (m.groupValues[2].ifEmpty { m.groupValues[1] }).trim().trim('"')
        }
        return null
    }

    fun sanitize(raw: String): String {
        val cleaned = forbidden.replace(raw.substringAfterLast('/').substringAfterLast('\\'), "_")
            .trim().trimStart('.')
            .ifBlank { "download" }
        // Dateisysteme erlauben 255 Byte; Endung bleibt beim Kürzen erhalten.
        if (cleaned.toByteArray().size <= 200) return cleaned
        val ext = cleaned.substringAfterLast('.', "").take(10)
        val base = cleaned.substringBeforeLast('.').take(150)
        return if (ext.isEmpty()) base else "$base.$ext"
    }
}
