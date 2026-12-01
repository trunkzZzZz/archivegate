package de.archivegate

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dagger.hilt.android.AndroidEntryPoint
import de.archivegate.browser.TabManager
import de.archivegate.ui.AppScaffold
import de.archivegate.ui.theme.ArchiveGateTheme
import de.archivegate.data.settings.Appearance
import de.archivegate.data.settings.SettingsRepository
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.channels.Channel
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var tabs: TabManager
    @Inject lateinit var settings: SettingsRepository

    private val destinations = Channel<String>(Channel.CONFLATED)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        setContent {
            val appearanceFlow = remember { settings.settings.map { it.appearance } }
            val appearance by appearanceFlow.collectAsStateWithLifecycle(initialValue = Appearance.SYSTEM)
            ArchiveGateTheme(appearance) {
                AppScaffold(requestedDestination = destinations)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent?.getStringExtra(EXTRA_DESTINATION)?.let { destinations.trySend(it) }
    }

    override fun onDestroy() {
        // "Beim Beenden löschen": greift, wenn die App wirklich beendet wird (nicht bei Rotation).
        // Wird der Prozess hart beendet, räumt TabManager.prepare() beim nächsten Start auf.
        if (isFinishing && !isChangingConfigurations) {
            tabs.closeAll(clearData = tabs.privateMode.value)
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_DESTINATION = "destination"
    }
}
