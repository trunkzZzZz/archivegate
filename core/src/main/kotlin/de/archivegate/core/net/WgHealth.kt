package de.archivegate.core.net

/** Momentaufnahme der WireGuard-Peer-Statistik (Summe über alle Peers bzw. jüngster Handshake). */
data class WgSample(
    val atMillis: Long,
    /** 0 = noch nie ein Handshake. */
    val latestHandshakeMillis: Long,
    val rxBytes: Long,
    val txBytes: Long,
)

/**
 * Bewertet, ob der WireGuard-Server antwortet. WireGuard selbst meldet keinen "Verbindungsabbruch":
 * Ein Tunnel zu einem toten Server bleibt formal "UP", Pakete laufen ins Leere.
 */
object WgHealth {
    /** So lange darf der erste Handshake nach dem Aufbau dauern. */
    const val INITIAL_HANDSHAKE_TIMEOUT_MS = 15_000L

    /** WireGuard-Protokoll: Nach REJECT_AFTER_TIME (180 s) ohne neuen Handshake sind die Schlüssel ungültig. */
    const val REJECT_AFTER_MS = 180_000L

    /** Puffer für Neuversuche (alle 5 s) und Messintervall. */
    const val GRACE_MS = 15_000L

    /** Erster Handshake geschafft, wenn er nach Beginn des Aufbaus stattfand. */
    fun initialHandshakeDone(sample: WgSample, upStartedAtMillis: Long): Boolean =
        sample.latestHandshakeMillis > 0 && sample.latestHandshakeMillis >= upStartedAtMillis - CLOCK_SKEW_MS

    /**
     * Server gilt als ausgefallen, wenn die App seit der letzten Messung gesendet hat, aber der letzte
     * Handshake länger als [REJECT_AFTER_MS] + [GRACE_MS] zurückliegt: WireGuard hätte bei Verkehr
     * längst neu verhandelt. Ein ruhender Tunnel (kein Senden) gilt NICHT als tot – ohne Verkehr
     * finden auch keine Handshakes statt.
     */
    fun serverLost(previous: WgSample, current: WgSample): Boolean {
        val sending = current.txBytes > previous.txBytes
        val handshakeAge = current.atMillis - current.latestHandshakeMillis
        return sending && current.latestHandshakeMillis > 0 && handshakeAge > REJECT_AFTER_MS + GRACE_MS
    }

    /** Toleranz zwischen der Uhr des Go-Backends und System.currentTimeMillis(). */
    private const val CLOCK_SKEW_MS = 2_000L
}
