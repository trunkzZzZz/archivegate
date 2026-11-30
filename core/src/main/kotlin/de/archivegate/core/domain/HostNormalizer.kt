package de.archivegate.core.domain

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Bringt URLs/Hosts aus unterschiedlichen Quellen auf eine vergleichbare Form:
 * Kleinschreibung, ohne "www.", IDN als Punycode (OkHttp erledigt das beim Parsen),
 * keine IP-Literale. Punycode ist wichtig, damit Homoglyph-Domains
 * (z. B. kyrillisches "а") nicht mit der echten Domain verschmelzen.
 */
object HostNormalizer {

    fun normalize(raw: String): String? {
        val trimmed = raw.trim().trim('/', ' ', '​')
        if (trimmed.isEmpty()) return null
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val url = withScheme.toHttpUrlOrNull() ?: return null
        var host = url.host.lowercase().trimEnd('.')
        if (host.startsWith("www.")) host = host.removePrefix("www.")
        if (!host.contains('.')) return null
        if (isIpLiteral(host)) return null
        return host
    }

    /** Kanonische Start-URL für einen Host. Onion-Dienste laufen typischerweise ohne TLS. */
    fun canonicalUrl(host: String): String =
        if (host.endsWith(".onion")) "http://$host/" else "https://$host/"

    private fun isIpLiteral(host: String): Boolean =
        host.contains(':') || host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))
}
