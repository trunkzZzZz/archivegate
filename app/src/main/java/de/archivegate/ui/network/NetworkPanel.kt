package de.archivegate.ui.network

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.archivegate.R
import de.archivegate.core.net.BridgeMode
import de.archivegate.core.net.NetworkTier
import de.archivegate.data.settings.AppSettings
import de.archivegate.data.settings.SettingsRepository
import de.archivegate.net.NetStatus
import de.archivegate.net.NetworkController
import de.archivegate.net.NetworkState
import de.archivegate.net.tor.TorController
import de.archivegate.net.wg.WireGuardManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import de.archivegate.ui.theme.LocalStatusColors
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class NetworkViewModel @Inject constructor(
    private val network: NetworkController,
    private val settings: SettingsRepository,
    private val tor: TorController,
    private val wireGuard: WireGuardManager,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val state: StateFlow<NetworkState> = network.state
    val appSettings: StateFlow<AppSettings> = settings.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())
    val wgProfiles: StateFlow<List<String>> = wireGuard.profiles

    /** Ergebnis des letzten Imports für eine Rückmeldung in der UI. */
    val importResult = MutableStateFlow<Result<String>?>(null)

    fun importFile(uri: Uri) = viewModelScope.launch {
        val result = runCatching {
            withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?.takeIf { it.size < 64 * 1024 }?.decodeToString()
                    ?: error("Datei leer oder zu groß")
            }
        }.fold(
            onSuccess = { wireGuard.import(it, displayName(uri) ?: "profil") },
            onFailure = { Result.failure(it) },
        )
        importResult.value = result
    }

    fun importText(text: String) = viewModelScope.launch {
        importResult.value = wireGuard.import(text, "qr")
    }

    // Den Tunnel-Neuaufbau bei gewähltem WireGuard übernimmt der NetworkController (beobachtet das
    // aktive Profil) – hier zusätzlich auszulösen, ergab im Gerätetest zwei Aufbauversuche.
    fun selectProfile(name: String) = viewModelScope.launch { wireGuard.select(name) }

    fun deleteProfile(name: String) = viewModelScope.launch { wireGuard.delete(name) }

    private fun displayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    /** Wahl gilt auch als neue Startstufe. Ist sie schon gespeichert (z. B. nach Auto-Wechsel), direkt umschalten. */
    fun choose(tier: NetworkTier) = viewModelScope.launch {
        if (settings.settings.first().networkTier != tier) settings.setNetworkTier(tier) else network.switchTo(tier)
    }

    fun setAutoFallback(enabled: Boolean) = viewModelScope.launch { settings.setAutoFallback(enabled) }
    fun setBridges(mode: BridgeMode, custom: String) = viewModelScope.launch { settings.setBridges(mode, custom) }
    fun newIdentity() = viewModelScope.launch { tor.newIdentity() }
}

/** Kompakte Statuszeile unter der Adresszeile; Tippen öffnet das Netzwerk-Panel. */
@Composable
fun NetworkStatusBar(
    state: NetworkState,
    onClick: () -> Unit,
    /** Rechts in der Zeile, z. B. der Blocker-Zähler (eigener Klick-Bereich). */
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val colors = LocalStatusColors.current
    val (icon, color, text) = when {
        state.killSwitchActive && state.status == NetStatus.FAILED ->
            Triple(Icons.Default.Block, colors.bad, stringResource(R.string.net_killswitch, state.tier.label, state.detail.orEmpty()))
        state.status == NetStatus.CONNECTING ->
            Triple(Icons.Default.Security, colors.warn, stringResource(R.string.net_connecting, state.tier.label, state.progress ?: 0))
        state.tier == NetworkTier.TOR -> Triple(Icons.Default.Security, colors.tor, stringResource(R.string.net_tor_ready))
        state.tier == NetworkTier.WIREGUARD -> Triple(Icons.Default.VpnLock, colors.ok, stringResource(R.string.net_wg_ready))
        else -> Triple(Icons.Default.Dns, colors.neutral, stringResource(R.string.net_doh_ready))
    }
    Surface(color = color.copy(alpha = 0.12f), modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp).heightIn(min = 26.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, null, tint = color, modifier = Modifier.size(14.dp))
                Text(
                    text,
                    color = color,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp).weight(1f),
                )
                trailing()
            }
            if (state.status == NetStatus.CONNECTING && state.progress != null) {
                LinearProgressIndicator(
                    progress = { state.progress / 100f },
                    color = color,
                    trackColor = Color.Transparent,
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkPanel(onDismiss: () -> Unit, viewModel: NetworkViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val s by viewModel.appSettings.collectAsStateWithLifecycle()

    // Voll geöffnet starten: Der Inhalt ist länger als ein halbes Sheet, und der Übergang
    // halb -> voll per Wischgeste ließ das Sheet danach keine Tipps mehr annehmen (Gerätetest).
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.net_title), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))

            TierRow(NetworkTier.DOH, stringResource(R.string.net_doh_desc), state)
            { viewModel.choose(NetworkTier.DOH) }
            TierRow(NetworkTier.TOR, stringResource(R.string.net_tor_desc), state)
            { viewModel.choose(NetworkTier.TOR) }
            TierRow(NetworkTier.WIREGUARD, stringResource(R.string.net_wg_desc), state)
            { viewModel.choose(NetworkTier.WIREGUARD) }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.net_auto_title), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(R.string.net_auto_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = s.autoFallback, onCheckedChange = viewModel::setAutoFallback)
            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            BridgeSettings(s, onSave = viewModel::setBridges)

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            WireGuardProfiles(viewModel, s.wgActiveProfile)

            if (state.tier == NetworkTier.TOR && state.status == NetStatus.READY) {
                TextButton(onClick = { viewModel.newIdentity() }) { Text(stringResource(R.string.net_new_identity)) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun TierRow(tier: NetworkTier, description: String, state: NetworkState, onSelect: () -> Unit) {
    val active = state.tier == tier
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onSelect).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = active, onClick = onSelect)
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(tier.label, style = MaterialTheme.typography.bodyLarge, fontWeight = if (active) FontWeight.SemiBold else null)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (active && state.status == NetStatus.FAILED) {
                Text(state.detail.orEmpty(), style = MaterialTheme.typography.bodySmall, color = LocalStatusColors.current.bad)
            }
        }
        if (active && state.status == NetStatus.CONNECTING) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun WireGuardProfiles(viewModel: NetworkViewModel, active: String?) {
    val profiles by viewModel.wgProfiles.collectAsStateWithLifecycle()
    val result by viewModel.importResult.collectAsStateWithLifecycle()
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::importFile)
    }
    val scanPrompt = stringResource(R.string.net_wg_scan_prompt)
    val scanQr = rememberLauncherForActivityResult(ScanContract()) { r ->
        r.contents?.let(viewModel::importText)
    }

    Text(stringResource(R.string.net_wg_title), style = MaterialTheme.typography.bodyLarge)
    Text(
        stringResource(R.string.net_wg_profiles_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    profiles.forEach { name ->
        Row(
            Modifier.fillMaxWidth().clickable { viewModel.selectProfile(name) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = name == active, onClick = { viewModel.selectProfile(name) })
            Text(name, Modifier.weight(1f))
            IconButton(onClick = { viewModel.deleteProfile(name) }) {
                Icon(Icons.Default.Delete, stringResource(R.string.delete))
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { pickFile.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.net_wg_import_file)) }
        TextButton(onClick = {
            scanQr.launch(
                ScanOptions()
                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setBeepEnabled(false)
                    .setOrientationLocked(false)
                    .setPrompt(scanPrompt),
            )
        }) { Text(stringResource(R.string.net_wg_import_qr)) }
    }
    result?.let { r ->
        val colors = LocalStatusColors.current
        Text(
            r.fold(
                onSuccess = { stringResource(R.string.net_wg_imported, it) },
                onFailure = { stringResource(R.string.net_wg_import_failed, it.message.orEmpty()) },
            ),
            color = if (r.isSuccess) colors.ok else colors.bad,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun BridgeSettings(s: AppSettings, onSave: (BridgeMode, String) -> Unit) {
    var mode by remember(s.bridgeMode) { mutableStateOf(s.bridgeMode) }
    var custom by remember(s.customBridges) { mutableStateOf(s.customBridges) }
    Text(stringResource(R.string.net_bridges_title), style = MaterialTheme.typography.bodyLarge)
    Text(
        stringResource(R.string.net_bridges_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
        listOf(BridgeMode.NONE to R.string.net_bridges_none, BridgeMode.OBFS4 to R.string.net_bridges_obfs4,
            BridgeMode.SNOWFLAKE to R.string.net_bridges_snowflake, BridgeMode.CUSTOM to R.string.net_bridges_custom)
            .forEach { (m, label) ->
                FilterChip(selected = mode == m, onClick = { mode = m }, label = { Text(stringResource(label)) })
            }
    }
    if (mode == BridgeMode.CUSTOM) {
        OutlinedTextField(
            value = custom,
            onValueChange = { custom = it },
            label = { Text(stringResource(R.string.net_bridges_custom_hint)) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
        )
    }
    val changed = mode != s.bridgeMode || (mode == BridgeMode.CUSTOM && custom.trim() != s.customBridges)
    if (changed) {
        TextButton(onClick = { onSave(mode, custom) }) { Text(stringResource(R.string.net_bridges_apply)) }
    }
}
