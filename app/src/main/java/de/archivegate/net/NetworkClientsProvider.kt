package de.archivegate.net

import android.util.Log
import de.archivegate.BuildConfig
import de.archivegate.core.net.DohClientFactory
import de.archivegate.core.net.DohResolver
import de.archivegate.core.net.NetworkClients
import de.archivegate.core.net.NetworkTier
import de.archivegate.core.net.UserAgent
import de.archivegate.core.net.UserAgentInterceptor
import de.archivegate.data.settings.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Liefert die App-eigenen HTTP-Pfade (Domain-Finder, Prober) passend zur aktiven Stufe:
 *  - DoH: OkHttp mit DNS-over-HTTPS
 *  - Tor: OkHttp über den lokalen SOCKS-Port, Namensauflösung durch Tor, lokales DNS gesperrt
 *  - Kill-Switch: ein Client, der jede Anfrage verweigert
 */
@Singleton
class NetworkClientsProvider @Inject constructor(
    private val settings: SettingsRepository,
    private val network: NetworkController,
) {
    private sealed interface Key {
        data class Doh(val resolver: DohResolver, val customUrl: String) : Key
        data class Tor(val port: Int) : Key
    }

    private val lock = Mutex()
    private var cached: Pair<Key, NetworkClients>? = null

    suspend fun current(): NetworkClients {
        network.awaitReady(READY_TIMEOUT_MS)
        val net = network.state.value
        val key: Key = when {
            net.status != NetStatus.READY && net.tier.anonymizing -> return killSwitch(net.detail)
            net.tier == NetworkTier.TOR -> Key.Tor(requireNotNull(net.socksPort))
            else -> settings.settings.first().let { Key.Doh(it.dohResolver, it.customDohUrl) }
        }
        return lock.withLock {
            cached?.takeIf { it.first == key }?.second ?: create(key).also { cached = key to it }
        }
    }

    private fun create(key: Key): NetworkClients = when (key) {
        is Key.Doh -> DohClientFactory.clients(key.resolver, key.customUrl, userAgent)
        is Key.Tor -> torClients(key.port)
    }

    private fun torClients(port: Int): NetworkClients {
        val noLocalDns = Dns { host -> throw UnknownHostException("Lokale DNS-Auflösung über Tor gesperrt: $host") }
        val http = DohClientFactory.baseClient().newBuilder()
            // OkHttp übergibt dem SOCKS-Proxy den unaufgelösten Hostnamen -> Tor löst auf.
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress(NetworkController.LOCALHOST, port)))
            .dns(noLocalDns)
            .addInterceptor(UserAgentInterceptor(userAgent))
            .build()
        return object : NetworkClients {
            override val http = http
            override val systemDns = noLocalDns
            override val secureDns = noLocalDns
            override val resolvesLocally = false
        }
    }

    private fun killSwitch(reason: String?): NetworkClients {
        val blocked = OkHttpClient.Builder()
            .addInterceptor { throw IOException("Kill-Switch aktiv: ${reason ?: "anonyme Verbindung nicht bereit"}") }
            .build()
        val noDns = Dns { throw UnknownHostException("Kill-Switch aktiv") }
        return object : NetworkClients {
            override val http = blocked
            override val systemDns = noDns
            override val secureDns = noDns
            override val resolvesLocally = false
        }
    }

    companion object {
        private const val READY_TIMEOUT_MS = 200_000L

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
