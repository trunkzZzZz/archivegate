package de.archivegate.net.tor

import android.util.Log
import de.archivegate.core.net.BridgeLine
import de.archivegate.core.net.BridgeMode
import de.archivegate.core.net.DohClientFactory
import de.archivegate.core.net.MoatBridges
import de.archivegate.core.net.await
import de.archivegate.data.settings.AppSettings
import de.archivegate.data.settings.SettingsRepository
import de.archivegate.net.NetworkClientsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Liefert die Bridges für den gewählten Modus. Eingebaute Bridges kommen – wie bei
 * Tor Browser – vom Moat-Dienst des Tor Project und werden zwischengespeichert;
 * im Code stehen keine Bridge-Adressen.
 */
@Singleton
class BridgeRepository @Inject constructor(
    private val settings: SettingsRepository,
) {
    class NoBridgesException(message: String) : IOException(message)

    suspend fun bridgesFor(s: AppSettings): List<BridgeLine> = when (s.bridgeMode) {
        BridgeMode.NONE -> emptyList()
        BridgeMode.CUSTOM -> s.customBridges.lines().mapNotNull(BridgeLine::parse)
            .ifEmpty { throw NoBridgesException("Keine gültigen eigenen Bridges eingetragen") }
        BridgeMode.OBFS4 -> builtin("obfs4")
        BridgeMode.SNOWFLAKE -> builtin("snowflake")
    }

    private suspend fun builtin(transport: String): List<BridgeLine> {
        val cached = settings.moatCache()
        val fresh = cached != null && System.currentTimeMillis() - cached.second < MAX_AGE_MS
        val json = if (fresh) cached!!.first else fetchOrNull() ?: cached?.first
        val lines = json?.let { runCatching { MoatBridges.parse(it) }.getOrNull() }?.get(transport).orEmpty()
        if (lines.isEmpty()) {
            throw NoBridgesException(
                "Eingebaute $transport-Bridges nicht verfügbar (bridges.torproject.org nicht erreichbar). " +
                    "Trag eigene Bridges ein.",
            )
        }
        return lines
    }

    /** Direkt per DoH – vor dem Tor-Start gibt es noch keinen anonymen Weg. */
    private suspend fun fetchOrNull(): String? = try {
        val s = settings.settings.first()
        val client = DohClientFactory.clients(s.dohResolver, s.customDohUrl, NetworkClientsProvider.userAgent).http
            .newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
        val request = Request.Builder()
            .url(MoatBridges.BUILTIN_URL)
            .post(MoatBridges.REQUEST_BODY.toRequestBody("application/vnd.api+json".toMediaType()))
            .build()
        client.newCall(request).await().use { r ->
            if (!r.isSuccessful) null else r.body.string().also { settings.setMoatCache(it, System.currentTimeMillis()) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Moat nicht erreichbar", e)
        null
    }

    companion object {
        private const val TAG = "Bridges"
        private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    }
}
