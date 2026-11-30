package de.archivegate.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import de.archivegate.browser.BrowserRoute
import de.archivegate.browser.GateExtension
import de.archivegate.browser.GeckoRuntimeProvider
import de.archivegate.data.settings.SettingsRepository
import kotlinx.coroutines.runBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebRequestError
import javax.inject.Inject

/**
 * Proxy-Spike: Route setzen und eine URL in einer unsichtbaren Session laden.
 *
 *   adb shell am broadcast -n de.archivegate/.debug.SpikeReceiver \
 *       --es route socks:127.0.0.1:1 --es url https://example.com
 *
 * Ergebnis in `adb logcat -s Spike`.
 */
@AndroidEntryPoint
class SpikeReceiver : BroadcastReceiver() {

    @Inject lateinit var runtimeProvider: GeckoRuntimeProvider
    @Inject lateinit var gate: GateExtension
    @Inject lateinit var settings: SettingsRepository

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getBooleanExtra("reset_download_folder", false)) {
            // Simuliert den Erststart: nächster Download fragt wieder nach dem Ordner.
            runBlocking { settings.setDownloadTreeUri(null) }
            Log.i(TAG, "Download-Ordner zurückgesetzt")
            return
        }
        gate.install()
        intent.getStringExtra("route")?.let { gate.setRoute(parseRoute(it)) }
        val url = intent.getStringExtra("url") ?: return
        val private = intent.getBooleanExtra("private", true)
        val s = session ?: GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(private).build()).also {
            it.navigationDelegate = navigation
            it.progressDelegate = progress
            it.open(runtimeProvider.get())
            session = it
        }
        Log.i(TAG, "lade $url (route=${intent.getStringExtra("route")}, applied=${gate.appliedRoute.value})")
        s.loadUri(url)
    }

    private fun parseRoute(raw: String): BrowserRoute = when {
        raw == "direct" -> BrowserRoute.Direct
        raw.startsWith("socks:") -> raw.removePrefix("socks:").split(':').let { BrowserRoute.Socks(it[0], it[1].toInt()) }
        else -> BrowserRoute.Block(raw)
    }

    companion object {
        private const val TAG = "Spike"
        private var session: GeckoSession? = null

        private val navigation = object : GeckoSession.NavigationDelegate {
            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
                Log.i(TAG, "RESULT loadError uri=$uri category=${error.category} code=${error.code}")
                return null
            }
        }
        private val progress = object : GeckoSession.ProgressDelegate {
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                Log.i(TAG, "RESULT pageStop success=$success")
            }
            override fun onSecurityChange(session: GeckoSession, info: GeckoSession.ProgressDelegate.SecurityInformation) {
                Log.i(TAG, "security host=${info.host} secure=${info.isSecure}")
            }
        }
    }
}
