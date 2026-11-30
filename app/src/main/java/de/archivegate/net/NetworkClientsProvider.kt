package de.archivegate.net

import android.util.Log
import de.archivegate.BuildConfig
import de.archivegate.core.net.DohClientFactory
import de.archivegate.core.net.UserAgent
import de.archivegate.core.net.DohResolver
import de.archivegate.core.net.NetworkClients
import de.archivegate.data.settings.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Liefert die Netzwerkpfade passend zur aktiven Stufe. In Modul 1 ist das nur
 * DoH; Modul 3 erweitert das um Tor/WireGuard und den Kill-Switch.
 * Clients werden pro Konfiguration gecacht, damit Connection-Pools erhalten bleiben.
 */
@Singleton
class NetworkClientsProvider @Inject constructor(
    private val settings: SettingsRepository,
) {
    private data class Key(val resolver: DohResolver, val customUrl: String)

    private val lock = Mutex()
    private var cached: Pair<Key, NetworkClients>? = null

    suspend fun current(): NetworkClients {
        val s = settings.settings.first()
        val key = Key(s.dohResolver, s.customDohUrl)
        return lock.withLock {
            cached?.takeIf { it.first == key }?.second
                ?: DohClientFactory.clients(key.resolver, key.customUrl, userAgent).also { cached = key to it }
        }
    }

    companion object {
        val userAgent: String = UserAgent.build(BuildConfig.VERSION_NAME, BuildConfig.CONTACT_URL)

        init {
            if (BuildConfig.CONTACT_URL.isBlank()) {
                Log.w(
                    "NetworkClients",
                    "archivegate.contactUrl ist nicht gesetzt – Wikidata/Wikipedia antworten dann mit HTTP 403.",
                )
            }
        }
    }
}
