package de.archivegate.browser

import android.content.Context
import android.util.Log
import androidx.annotation.MainThread
import dagger.hilt.android.qualifiers.ApplicationContext
import de.archivegate.BuildConfig
import de.archivegate.core.net.DohResolver
import de.archivegate.data.settings.AppSettings
import de.archivegate.data.settings.Appearance
import de.archivegate.data.settings.SettingsRepository
import de.archivegate.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Genau eine GeckoRuntime pro Prozess (Gecko erlaubt keine zweite).
 *
 * Datenschutz-Voreinstellungen:
 *  - DNS ausschließlich per DoH (TRR-Modus 3) – Provider-DNS-Sperren greifen nicht.
 *  - Strikter Tracking-Schutz, Drittanbieter-Cookies isoliert, Tracking-Parameter entfernt.
 *  - Safe Browsing aus (würde Google kontaktieren), kein Passwort-Autofill.
 */
@Singleton
class GeckoRuntimeProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    private var runtime: GeckoRuntime? = null

    @MainThread
    fun get(): GeckoRuntime = runtime ?: create().also { runtime = it }

    private fun create(): GeckoRuntime {
        val contentBlocking = ContentBlocking.Settings.Builder()
            .antiTracking(ContentBlocking.AntiTracking.STRICT)
            .strictSocialTrackingProtection(true)
            .safeBrowsing(ContentBlocking.SafeBrowsing.NONE)
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .cookiePurging(true)
            .queryParameterStrippingEnabled(true)
            .queryParameterStrippingPrivateBrowsingEnabled(true)
            .build()

        val runtimeSettings = GeckoRuntimeSettings.Builder()
            .trustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_ONLY)
            .trustedRecursiveResolverUri(trrUri(AppSettings()))
            .contentBlocking(contentBlocking)
            .loginAutofillEnabled(false)
            .aboutConfigEnabled(false)
            .consoleOutput(BuildConfig.DEBUG)
            .remoteDebuggingEnabled(BuildConfig.DEBUG)
            .build()

        val created = GeckoRuntime.create(context, runtimeSettings)
        observeResolver(created)
        return created
    }

    /** Resolver-Wechsel in den Einstellungen sofort übernehmen – ohne Neustart. */
    private fun observeResolver(runtime: GeckoRuntime) {
        appScope.launch(Dispatchers.Main) {
            settings.settings
                .map { trrUri(it) }
                .distinctUntilChanged()
                .collect { uri ->
                    runtime.settings.setTrustedRecursiveResolverUri(uri)
                    runtime.settings.setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_ONLY)
                    Log.i(TAG, "DoH-Resolver: $uri")
                }
        }
        // Erscheinungsbild der App auch für Webseiten (prefers-color-scheme) und die Fehlerseite.
        appScope.launch(Dispatchers.Main) {
            settings.settings
                .map { it.appearance }
                .distinctUntilChanged()
                .collect { appearance ->
                    runtime.settings.setPreferredColorScheme(
                        when (appearance) {
                            Appearance.SYSTEM -> GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM
                            Appearance.LIGHT -> GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
                            Appearance.DARK -> GeckoRuntimeSettings.COLOR_SCHEME_DARK
                        },
                    )
                }
        }
    }

    companion object {
        private const val TAG = "GeckoRuntime"

        fun trrUri(s: AppSettings): String = when {
            s.dohResolver == DohResolver.CUSTOM && s.customDohUrl.startsWith("https://") -> s.customDohUrl
            s.dohResolver == DohResolver.CUSTOM -> DohResolver.CLOUDFLARE.url
            else -> s.dohResolver.url
        }
    }
}
