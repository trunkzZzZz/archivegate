package de.archivegate.core.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class BridgeMode(val label: String) {
    NONE("Keine Bridges"),
    OBFS4("obfs4 (eingebaut)"),
    SNOWFLAKE("Snowflake (eingebaut)"),
    CUSTOM("Eigene Bridges"),
}

/** Eine Bridge-Zeile, z. B. `obfs4 1.2.3.4:443 FINGERPRINT cert=... iat-mode=0`. */
data class BridgeLine(val raw: String, val transport: String, val address: String, val args: Map<String, String>) {
    companion object {
        /** Akzeptiert auch Zeilen mit vorangestelltem "Bridge ". Liefert null bei Müll. */
        fun parse(line: String): BridgeLine? {
            val cleaned = line.trim().removePrefix("Bridge ").trim()
            if (cleaned.isEmpty() || cleaned.startsWith("#")) return null
            val parts = cleaned.split(Regex("\\s+"))
            if (parts.size < 2) return null
            val (transport, address) = if (parts[0].contains(':')) "vanilla" to parts[0] else parts[0] to parts[1]
            if (!address.matches(Regex("""(\d{1,3}(\.\d{1,3}){3}|\[[0-9a-fA-F:]+\]):\d{1,5}"""))) return null
            val args = parts.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
            return BridgeLine(cleaned, transport, address, args)
        }
    }
}

object MoatBridges {
    /** Endpunkt des Tor Project für die eingebauten Bridges (auch von Tor Browser genutzt). */
    const val BUILTIN_URL = "https://bridges.torproject.org/moat/circumvention/builtin"
    const val REQUEST_BODY = """{"version":"0.1.0"}"""

    /** JSON `{ "obfs4": ["..."], "snowflake": ["..."], ... }` -> Transport -> gültige Zeilen. */
    fun parse(json: String): Map<String, List<BridgeLine>> {
        val root = Json.parseToJsonElement(json).jsonObject
        return root.mapNotNull { (transport, value) ->
            val lines = (value as? JsonArray)?.mapNotNull { BridgeLine.parse(it.jsonPrimitive.content) }.orEmpty()
            if (lines.isEmpty()) null else transport to lines
        }.toMap()
    }
}

/**
 * Erzeugt die torrc-Ergänzungen für ArchiveGate. Tor läuft rein als Client; die
 * Transport-Plugins (obfs4/Snowflake) laufen über IPtProxy als lokale SOCKS-Proxys.
 */
object TorrcBuilder {

    const val MAX_CIRCUIT_DIRTINESS_S = 3600

    fun build(bridges: List<BridgeLine>, transportPorts: Map<String, Int>): String = buildString {
        appendLine("ClientOnly 1")
        appendLine("AvoidDiskWrites 1")
        appendLine("SafeSocks 0")
        // Remote-DNS über SOCKS ist Pflicht (Gecko: proxyDNS=true, OkHttp: unaufgelöste Adressen).
        appendLine("ClientRejectInternalAddresses 1")
        // Circuit (und damit Ausgangs-IP) bis zu 60 statt 10 Minuten behalten: DDoS-Guard bindet seine
        // Prüfung an die IP, jeder Wechsel brachte ein neues Captcha. Websites bleiben trotzdem
        // voneinander getrennt – die Gate-Erweiterung isoliert per SOCKS-Benutzername (IsolateSOCKSAuth).
        appendLine("MaxCircuitDirtiness $MAX_CIRCUIT_DIRTINESS_S")
        bridgeConf(bridges, transportPorts).filter { it != "UseBridges 0" }.forEach(::appendLine)
    }

    /**
     * Bridge-Teil der Konfiguration als `Schlüssel Wert`-Zeilen – für die torrc und für
     * `SETCONF` zur Laufzeit (Tor lässt sich im selben Prozess nicht sicher neu starten).
     * Ohne nutzbare Bridges: `UseBridges 0`; die alten Bridge-Zeilen setzt der Aufrufer zurück.
     */
    fun bridgeConf(bridges: List<BridgeLine>, transportPorts: Map<String, Int>): List<String> {
        val usable = bridges.filter { it.transport == "vanilla" || it.transport in transportPorts }
        if (usable.isEmpty()) return listOf("UseBridges 0")
        return buildList {
            add("UseBridges 1")
            usable.map { it.transport }.distinct().filter { it != "vanilla" }.forEach { t ->
                add("ClientTransportPlugin $t socks5 127.0.0.1:${transportPorts.getValue(t)}")
            }
            usable.forEach { add("Bridge ${it.raw}") }
        }
    }

    /**
     * Befehlsfolge für den Bridge-Wechsel zur Laufzeit. Tor prüft jeden Befehl für sich, daher
     * muss jeder Zwischenzustand gültig sein (Bridges leeren, solange `UseBridges 1` gilt,
     * lehnt Tor ab). Ein `SETCONF` mit Listen-Schlüsseln ersetzt die ganze Liste.
     */
    fun reconfigureCommands(bridges: List<BridgeLine>, transportPorts: Map<String, Int>): List<TorConfCommand> {
        val conf = bridgeConf(bridges, transportPorts)
        if (conf == listOf("UseBridges 0")) {
            return listOf(TorConfCommand.Set(conf), TorConfCommand.Reset(listOf("Bridge", "ClientTransportPlugin")))
        }
        return buildList {
            add(TorConfCommand.Set(conf))
            // Nur vanilla-Bridges: alte Transport-Plugins werden nicht mehr gebraucht.
            if (conf.none { it.startsWith("ClientTransportPlugin ") }) add(TorConfCommand.Reset(listOf("ClientTransportPlugin")))
        }
    }

    /** Transport-Name, wie IPtProxy ihn erwartet. */
    fun iptTransport(transport: String): String = when (transport) {
        "meek", "meek-azure" -> "meek_lite"
        else -> transport
    }
}

sealed interface TorConfCommand {
    /** `SETCONF` mit `Schlüssel Wert`-Zeilen. */
    data class Set(val lines: List<String>) : TorConfCommand
    /** `RESETCONF` – Schlüssel auf den Standard (leere Liste) zurück. */
    data class Reset(val keys: List<String>) : TorConfCommand
}

/** Fortschritt aus `GETINFO status/bootstrap-phase`, z. B. `NOTICE BOOTSTRAP PROGRESS=45 TAG=... SUMMARY="..."`. */
data class BootstrapStatus(val progress: Int, val summary: String) {
    companion object {
        private val progressRe = Regex("""PROGRESS=(\d+)""")
        private val summaryRe = Regex("""SUMMARY="([^"]*)"""")

        fun parse(line: String?): BootstrapStatus? {
            if (line == null) return null
            val p = progressRe.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            return BootstrapStatus(p.coerceIn(0, 100), summaryRe.find(line)?.groupValues?.get(1).orEmpty())
        }
    }
}
