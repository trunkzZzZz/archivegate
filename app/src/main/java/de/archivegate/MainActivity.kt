package de.archivegate

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dagger.hilt.android.AndroidEntryPoint
import de.archivegate.ui.domains.DomainsScreen
import de.archivegate.ui.theme.ArchiveGateTheme

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ArchiveGateTheme {
                // Navigation (Browser, Einstellungen) folgt mit Modul 2.
                DomainsScreen()
            }
        }
    }
}
