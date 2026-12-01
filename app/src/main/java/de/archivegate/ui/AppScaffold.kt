package de.archivegate.ui

import android.Manifest
import android.app.Activity
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dagger.hilt.android.lifecycle.HiltViewModel
import de.archivegate.R
import de.archivegate.downloads.DownloadController
import de.archivegate.net.NetworkController
import de.archivegate.net.NetworkEvent
import de.archivegate.core.net.NetworkTier
import de.archivegate.ui.bookmarks.BookmarksScreen
import de.archivegate.ui.browser.BrowserScreen
import de.archivegate.ui.domains.DomainsScreen
import de.archivegate.ui.downloads.DownloadsScreen
import de.archivegate.ui.settings.SettingsScreen
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class Destination(val route: String, val label: Int, val icon: ImageVector) {
    DOMAINS("domains", R.string.nav_domains, Icons.Default.VerifiedUser),
    BROWSER("browser", R.string.nav_browser, Icons.Default.Language),
    DOWNLOADS("downloads", R.string.nav_downloads, Icons.Default.Download),
    BOOKMARKS("bookmarks", R.string.nav_bookmarks, Icons.Default.Bookmarks),
    SETTINGS("settings", R.string.nav_settings_short, Icons.Default.Settings),
}

@HiltViewModel
class AppViewModel @Inject constructor(
    private val downloads: DownloadController,
    private val network: NetworkController,
) : ViewModel() {
    val locationRequest: StateFlow<String?> = downloads.locationRequest
    val networkEvents: SharedFlow<NetworkEvent> = network.events
    fun onLocationChosen(uri: Uri?) = downloads.onLocationChosen(uri)
    val vpnPermissionRequest: StateFlow<android.content.Intent?> = network.vpnPermissionRequest
    fun vpnPermissionShown() = network.vpnPermissionShown()

    /** Nach erteilter VPN-Berechtigung WireGuard erneut aktivieren. */
    fun onVpnPermission(granted: Boolean) {
        if (granted) network.switchTo(NetworkTier.WIREGUARD)
    }
}

@Composable
fun AppScaffold(
    requestedDestination: kotlinx.coroutines.channels.Channel<String>,
    viewModel: AppViewModel = hiltViewModel(),
) {
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination?.route
    val locationRequest by viewModel.locationRequest.collectAsStateWithLifecycle()

    fun navigate(dest: Destination) = nav.navigate(dest.route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    val showMessage: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }
    val showAction: (String, String, () -> Unit) -> Unit = { msg, label, action ->
        scope.launch {
            snackbar.currentSnackbarData?.dismiss() // Kette von Weiterleitungen: nur die neueste zeigen
            if (snackbar.showSnackbar(msg, actionLabel = label, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) action()
        }
    }

    val context = LocalContext.current
    val vpnPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        viewModel.onVpnPermission(result.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(Unit) {
        viewModel.networkEvents.collect { event ->
            val text = when (event) {
                is NetworkEvent.Switched -> context.getString(R.string.net_event_switched, event.reason, event.to.label)
                is NetworkEvent.KillSwitch -> context.getString(R.string.net_event_killswitch, event.tier.label, event.reason)
            }
            snackbar.showSnackbar(text)
        }
    }
    val vpnRequest by viewModel.vpnPermissionRequest.collectAsStateWithLifecycle()
    LaunchedEffect(vpnRequest) {
        vpnRequest?.let { intent ->
            viewModel.vpnPermissionShown()
            vpnPermission.launch(intent)
        }
    }
    LaunchedEffect(Unit) {
        requestedDestination.receiveAsFlow().collect { route ->
            Destination.entries.firstOrNull { it.route == route }?.let(::navigate)
        }
    }

    // --- Download-Ordner (SAF) und Benachrichtigungen ---
    val pickForDownload = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        viewModel.onLocationChosen(it)
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(locationRequest) {
        if (locationRequest != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    if (locationRequest != null) {
        AlertDialog(
            onDismissRequest = { viewModel.onLocationChosen(null) },
            title = { Text(stringResource(R.string.downloads_choose_folder_title)) },
            text = { Text(stringResource(R.string.downloads_choose_folder_text)) },
            confirmButton = { TextButton(onClick = { pickForDownload.launch(null) }) { Text(stringResource(R.string.downloads_choose_folder_confirm)) } },
            dismissButton = { TextButton(onClick = { viewModel.onLocationChosen(null) }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                Destination.entries.forEach { dest ->
                    NavigationBarItem(
                        selected = current == dest.route,
                        onClick = { navigate(dest) },
                        icon = { Icon(dest.icon, null) },
                        // labelSmall: fünf Einträge, "Lesezeichen" muss in eine Zeile passen.
                        label = { Text(stringResource(dest.label), maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = Destination.BROWSER.route,
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
        ) {
            composable(Destination.DOMAINS.route) {
                DomainsScreen(onOpenInBrowser = { navigate(Destination.BROWSER) })
            }
            composable(Destination.BROWSER.route) {
                BrowserScreen(onShowDomains = { navigate(Destination.DOMAINS) }, onMessage = showMessage, onAction = showAction)
            }
            composable(Destination.DOWNLOADS.route) {
                val downloadsVm: de.archivegate.ui.downloads.DownloadsViewModel = hiltViewModel()
                val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                    uri?.let(downloadsVm::changeFolder)
                }
                DownloadsScreen(onChangeFolder = { pickFolder.launch(null) }, onMessage = showMessage, viewModel = downloadsVm)
            }
            composable(Destination.BOOKMARKS.route) {
                BookmarksScreen(onOpened = { navigate(Destination.BROWSER) })
            }
            composable(Destination.SETTINGS.route) {
                SettingsScreen(onOpenBrowser = { navigate(Destination.BROWSER) }, onMessage = showMessage)
            }
        }
    }
}
