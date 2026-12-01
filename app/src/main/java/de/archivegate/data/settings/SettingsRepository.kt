package de.archivegate.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.booleanPreferencesKey
import de.archivegate.core.net.BridgeMode
import de.archivegate.core.net.DohResolver
import de.archivegate.core.net.NetworkTier
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Erscheinungsbild der App; [SYSTEM] folgt dem Dunkelmodus des Geräts. */
enum class Appearance { SYSTEM, LIGHT, DARK }

data class AppSettings(
    val dohResolver: DohResolver = DohResolver.CLOUDFLARE,
    val customDohUrl: String = "",
    val refreshIntervalHours: Int = DEFAULT_REFRESH_HOURS,
    val preferredHost: String? = null,
    /** true = Nutzer hat bewusst gewählt; dann nur bei Betrug automatisch wechseln. */
    val preferredIsManual: Boolean = false,
    val onionSeed: String = "",
    val lastRefreshAt: Long? = null,
    /** Private Tabs: keine Cookies/Verlauf auf Disk; Websitedaten werden beim Beenden gelöscht. */
    val privateMode: Boolean = true,
    /** Per SAF gewählter Download-Ordner (Tree-URI mit dauerhafter Berechtigung). */
    val downloadTreeUri: String? = null,
    /** Stufe, mit der die App startet. Automatische Wechsel gelten nur bis zum Neustart. */
    val networkTier: NetworkTier = NetworkTier.DOH,
    /** Bei erkannter Sperre automatisch zur nächsten Stufe wechseln. */
    val autoFallback: Boolean = true,
    /** Werbe-/Trackerblocker (uBlock Origin) aktiv. */
    val blockerEnabled: Boolean = true,
    val appearance: Appearance = Appearance.SYSTEM,
    /**
     * Bestandene DDoS-Guard-Prüfung der Archiv-Domains merken: Archiv-Domains laufen in einem
     * eigenen, dauerhaften Cookie-Speicher; alles andere bleibt privat.
     */
    val rememberArchiveCheck: Boolean = true,
    /** Version der Speicher-Aufteilung (Kontexte); für eine einmalige Bereinigung nach Updates. */
    val storageLayout: Int = 0,
    val bridgeMode: BridgeMode = BridgeMode.NONE,
    /** Eigene Bridge-Zeilen (eine pro Zeile), z. B. von bridges.torproject.org. */
    val customBridges: String = "",
    /** Name des aktiven WireGuard-Profils (Datei in filesDir/wireguard). */
    val wgActiveProfile: String? = null,
) {
    companion object {
        const val DEFAULT_REFRESH_HOURS = 24
        /** WorkManager erlaubt periodische Arbeit erst ab 15 Minuten; 1 h ist ein sinnvolles Minimum. */
        val REFRESH_HOUR_OPTIONS = listOf(6, 12, 24, 48, 168)
    }
}

@Singleton
class SettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) {
    val settings: Flow<AppSettings> = dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { p ->
            AppSettings(
                dohResolver = p[Keys.DOH_RESOLVER]?.let { runCatching { DohResolver.valueOf(it) }.getOrNull() }
                    ?: DohResolver.CLOUDFLARE,
                customDohUrl = p[Keys.CUSTOM_DOH_URL].orEmpty(),
                refreshIntervalHours = p[Keys.REFRESH_HOURS] ?: AppSettings.DEFAULT_REFRESH_HOURS,
                preferredHost = p[Keys.PREFERRED_HOST],
                preferredIsManual = p[Keys.PREFERRED_MANUAL] ?: false,
                onionSeed = p[Keys.ONION_SEED].orEmpty(),
                lastRefreshAt = p[Keys.LAST_REFRESH],
                privateMode = p[Keys.PRIVATE_MODE] ?: true,
                downloadTreeUri = p[Keys.DOWNLOAD_TREE],
                networkTier = p[Keys.NETWORK_TIER]?.let { runCatching { NetworkTier.valueOf(it) }.getOrNull() } ?: NetworkTier.DOH,
                autoFallback = p[Keys.AUTO_FALLBACK] ?: true,
                blockerEnabled = p[Keys.BLOCKER_ENABLED] ?: true,
                appearance = p[Keys.APPEARANCE]?.let { runCatching { Appearance.valueOf(it) }.getOrNull() } ?: Appearance.SYSTEM,
                rememberArchiveCheck = p[Keys.REMEMBER_ARCHIVE] ?: true,
                storageLayout = p[Keys.STORAGE_LAYOUT] ?: 0,
                bridgeMode = p[Keys.BRIDGE_MODE]?.let { runCatching { BridgeMode.valueOf(it) }.getOrNull() } ?: BridgeMode.NONE,
                customBridges = p[Keys.CUSTOM_BRIDGES].orEmpty(),
                wgActiveProfile = p[Keys.WG_PROFILE],
            )
        }

    suspend fun setPreferredHost(host: String?, manual: Boolean) = dataStore.edit { p ->
        if (host == null) p.remove(Keys.PREFERRED_HOST) else p[Keys.PREFERRED_HOST] = host
        p[Keys.PREFERRED_MANUAL] = manual && host != null
    }

    suspend fun setDohResolver(resolver: DohResolver, customUrl: String = "") = dataStore.edit { p ->
        p[Keys.DOH_RESOLVER] = resolver.name
        p[Keys.CUSTOM_DOH_URL] = customUrl.trim()
    }

    suspend fun setRefreshIntervalHours(hours: Int) = dataStore.edit { it[Keys.REFRESH_HOURS] = hours.coerceAtLeast(1) }

    suspend fun setOnionSeed(seed: String) = dataStore.edit { it[Keys.ONION_SEED] = seed.trim() }

    suspend fun setLastRefresh(at: Long) = dataStore.edit { it[Keys.LAST_REFRESH] = at }

    suspend fun setPrivateMode(enabled: Boolean) = dataStore.edit { it[Keys.PRIVATE_MODE] = enabled }

    suspend fun setDownloadTreeUri(uri: String?) = dataStore.edit { p ->
        if (uri == null) p.remove(Keys.DOWNLOAD_TREE) else p[Keys.DOWNLOAD_TREE] = uri
    }

    suspend fun setNetworkTier(tier: NetworkTier) = dataStore.edit { it[Keys.NETWORK_TIER] = tier.name }

    suspend fun setAutoFallback(enabled: Boolean) = dataStore.edit { it[Keys.AUTO_FALLBACK] = enabled }
    suspend fun setBlockerEnabled(enabled: Boolean) = dataStore.edit { it[Keys.BLOCKER_ENABLED] = enabled }
    suspend fun setAppearance(appearance: Appearance) = dataStore.edit { it[Keys.APPEARANCE] = appearance.name }
    suspend fun setRememberArchiveCheck(enabled: Boolean) = dataStore.edit { it[Keys.REMEMBER_ARCHIVE] = enabled }
    suspend fun setStorageLayout(version: Int) = dataStore.edit { it[Keys.STORAGE_LAYOUT] = version }

    suspend fun setBridges(mode: BridgeMode, custom: String) = dataStore.edit {
        it[Keys.BRIDGE_MODE] = mode.name
        it[Keys.CUSTOM_BRIDGES] = custom.trim()
    }

    /** Zwischengespeicherte Moat-Antwort (eingebaute Bridges), siehe BridgeRepository. */
    suspend fun moatCache(): Pair<String, Long>? = dataStore.data.first().let { p ->
        val json = p[Keys.MOAT_JSON] ?: return null
        json to (p[Keys.MOAT_FETCHED] ?: 0L)
    }

    suspend fun setMoatCache(json: String, fetchedAt: Long) = dataStore.edit {
        it[Keys.MOAT_JSON] = json
        it[Keys.MOAT_FETCHED] = fetchedAt
    }

    suspend fun setWgActiveProfile(name: String?) = dataStore.edit {
        if (name == null) it.remove(Keys.WG_PROFILE) else it[Keys.WG_PROFILE] = name
    }

    private object Keys {
        val WG_PROFILE = stringPreferencesKey("wg_profile")
        val NETWORK_TIER = stringPreferencesKey("network_tier")
        val AUTO_FALLBACK = booleanPreferencesKey("auto_fallback")
        val BLOCKER_ENABLED = booleanPreferencesKey("blocker_enabled")
        val APPEARANCE = stringPreferencesKey("appearance")
        val REMEMBER_ARCHIVE = booleanPreferencesKey("remember_archive_check")
        val STORAGE_LAYOUT = intPreferencesKey("storage_layout")
        val BRIDGE_MODE = stringPreferencesKey("bridge_mode")
        val CUSTOM_BRIDGES = stringPreferencesKey("custom_bridges")
        val MOAT_JSON = stringPreferencesKey("moat_json")
        val MOAT_FETCHED = longPreferencesKey("moat_fetched")
        val DOH_RESOLVER = stringPreferencesKey("doh_resolver")
        val CUSTOM_DOH_URL = stringPreferencesKey("custom_doh_url")
        val REFRESH_HOURS = intPreferencesKey("refresh_hours")
        val PREFERRED_HOST = stringPreferencesKey("preferred_host")
        val PREFERRED_MANUAL = booleanPreferencesKey("preferred_manual")
        val ONION_SEED = stringPreferencesKey("onion_seed")
        val LAST_REFRESH = longPreferencesKey("last_refresh")
        val PRIVATE_MODE = booleanPreferencesKey("private_mode")
        val DOWNLOAD_TREE = stringPreferencesKey("download_tree_uri")
    }
}
