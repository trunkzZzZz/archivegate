package de.archivegate.core.net

/**
 * Bereitet eine importierte wg-quick-Konfiguration (z. B. von Proton VPN) für ArchiveGate auf.
 * Die eigentliche Validierung übernimmt die WireGuard-Bibliothek (Config.parse) in der App.
 */
object WgConfigText {

    private val appFilter = Regex("""^\s*(IncludedApplications|ExcludedApplications)\s*=.*$""", RegexOption.IGNORE_CASE)
    private val section = Regex("""^\s*\[(\w+)]\s*$""")

    /**
     * Split-Tunneling: Nur diese App (inkl. GeckoView-Prozessen, gleiche UID) nutzt den Tunnel.
     * Vorhandene App-Filter werden ersetzt, damit eine Profil-Vorgabe nicht das ganze Gerät tunnelt.
     */
    fun restrictToApp(config: String, packageName: String): String {
        val out = StringBuilder()
        var inInterface = false
        var inserted = false
        for (line in config.replace("\r\n", "\n").lines()) {
            val sec = section.find(line)?.groupValues?.get(1)
            if (sec != null) {
                if (inInterface && !inserted) {
                    // Vor dem nächsten Abschnitt einfügen, nach den übrigen Interface-Zeilen.
                    while (out.endsWith("\n\n")) out.setLength(out.length - 1)
                    out.appendLine("IncludedApplications = $packageName").appendLine()
                    inserted = true
                }
                inInterface = sec.equals("Interface", ignoreCase = true)
            }
            if (inInterface && appFilter.matches(line)) continue
            out.appendLine(line)
        }
        if (inInterface && !inserted) {
            out.appendLine("IncludedApplications = $packageName")
            inserted = true
        }
        require(inserted) { "Kein [Interface]-Abschnitt gefunden" }
        return out.toString().trimEnd() + "\n"
    }

    /** Profilname aus Dateiname/Benutzereingabe; WireGuard erlaubt max. 15 Zeichen [a-zA-Z0-9_=+.-]. */
    fun profileName(raw: String): String =
        raw.substringAfterLast('/').removeSuffix(".conf")
            .replace(Regex("[^a-zA-Z0-9_=+.-]"), "_")
            .take(15)
            .ifBlank { "profil" }

    /** Grobe Vorprüfung, bevor die Bibliothek parst – für eine verständliche Fehlermeldung. */
    fun looksLikeWireGuard(text: String): Boolean =
        text.contains("[Interface]", ignoreCase = true) &&
            text.contains("[Peer]", ignoreCase = true) &&
            text.contains("PrivateKey", ignoreCase = true)
}
