package de.archivegate.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.archivegate.R
import de.archivegate.core.net.DohResolver
import de.archivegate.data.settings.AppSettings
import de.archivegate.data.settings.Appearance
import de.archivegate.ui.network.NetworkPanel
import de.archivegate.ui.theme.LocalStatusColors

@Composable
fun SettingsScreen(
    onOpenBrowser: () -> Unit,
    onMessage: (String) -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val network by viewModel.networkState.collectAsStateWithLifecycle()
    var showNetwork by remember { mutableStateOf(false) }
    var showClear by remember { mutableStateOf(false) }
    val dashboardFailed = stringResource(R.string.settings_blocker_not_ready)
    val cleared = stringResource(R.string.settings_clear_done)
    val clearFailed = stringResource(R.string.settings_clear_failed)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stringResource(R.string.nav_settings), style = MaterialTheme.typography.headlineSmall)

        // --- Verbindung ---
        Section(R.string.settings_section_connection)
        LinkRow(
            title = stringResource(R.string.settings_connection_title, network.tier.label),
            subtitle = stringResource(R.string.settings_connection_desc),
            onClick = { showNetwork = true },
        )

        // --- DNS-over-HTTPS ---
        Section(R.string.settings_section_doh)
        DohSettings(s, viewModel)

        // --- Domains ---
        Section(R.string.settings_section_domains)
        Text(stringResource(R.string.settings_refresh_title), style = MaterialTheme.typography.bodyLarge)
        RefreshIntervalChips(s.refreshIntervalHours, viewModel::setRefreshInterval)
        Spacer(Modifier.height(8.dp))
        OnionSetting(s.onionSeed, viewModel::saveOnion)

        // --- Datenschutz ---
        Section(R.string.settings_section_privacy)
        SwitchRow(
            title = stringResource(R.string.settings_private_title),
            subtitle = stringResource(R.string.settings_private_desc),
            checked = s.privateMode,
            onChange = viewModel::setPrivateMode,
        )
        SwitchRow(
            title = stringResource(R.string.settings_remember_check_title),
            subtitle = stringResource(R.string.settings_remember_check_desc),
            checked = s.rememberArchiveCheck,
            onChange = viewModel::setRememberArchiveCheck,
        )
        LinkRow(
            title = stringResource(R.string.settings_clear_title),
            subtitle = stringResource(R.string.settings_clear_desc),
            onClick = { showClear = true },
        )

        // --- Darstellung ---
        Section(R.string.settings_section_appearance)
        AppearanceChips(s.appearance, viewModel::setAppearance)

        // --- Werbeblocker ---
        Section(R.string.settings_section_blocker)
        SwitchRow(
            title = stringResource(R.string.blocker_menu_toggle),
            subtitle = stringResource(R.string.settings_blocker_desc),
            checked = s.blockerEnabled,
            onChange = viewModel::setBlockerEnabled,
        )
        LinkRow(
            title = stringResource(R.string.blocker_menu_settings),
            subtitle = stringResource(R.string.settings_blocker_lists_desc),
            enabled = s.blockerEnabled,
            onClick = { viewModel.openBlockerDashboard(onOpened = onOpenBrowser, onFailed = { onMessage(dashboardFailed) }) },
        )

        // --- Über ---
        Section(R.string.settings_section_about)
        Text(stringResource(R.string.settings_about_version, viewModel.appVersion), style = MaterialTheme.typography.bodyMedium)
        Text(
            stringResource(if (viewModel.contactConfigured) R.string.settings_about_contact_ok else R.string.settings_about_contact_missing),
            style = MaterialTheme.typography.bodySmall,
            color = if (viewModel.contactConfigured) MaterialTheme.colorScheme.onSurfaceVariant else LocalStatusColors.current.bad,
        )
        Text(
            stringResource(R.string.settings_about_licenses),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
    }

    if (showNetwork) NetworkPanel(onDismiss = { showNetwork = false })
    if (showClear) {
        ClearDataDialog(
            onDismiss = { showClear = false },
            onConfirm = { cache, site, history ->
                showClear = false
                viewModel.clearData(cache, site, history) { ok -> onMessage(if (ok) cleared else clearFailed) }
            },
        )
    }
}

@Composable
private fun DohSettings(s: AppSettings, viewModel: SettingsViewModel) {
    var custom by rememberSaveable(s.customDohUrl) { mutableStateOf(s.customDohUrl) }
    var customSelected by rememberSaveable(s.dohResolver) { mutableStateOf(s.dohResolver == DohResolver.CUSTOM) }
    var error by remember { mutableStateOf<String?>(null) }

    Text(
        stringResource(R.string.settings_doh_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    DohResolver.entries.forEach { r ->
        val selected = if (r == DohResolver.CUSTOM) customSelected else !customSelected && s.dohResolver == r
        Row(
            Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton) {
                customSelected = r == DohResolver.CUSTOM
                error = null
                viewModel.selectResolver(r)
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(12.dp))
            Text(r.label, style = MaterialTheme.typography.bodyLarge)
        }
    }
    if (customSelected) {
        OutlinedTextField(
            value = custom,
            onValueChange = { custom = it; error = null },
            label = { Text(stringResource(R.string.settings_doh_custom_hint)) },
            singleLine = true,
            isError = error != null,
            supportingText = {
                Text(error ?: if (s.dohResolver == DohResolver.CUSTOM) stringResource(R.string.settings_doh_custom_active) else stringResource(R.string.settings_doh_custom_pending))
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(onClick = { error = viewModel.saveCustomDoh(custom) }) { Text(stringResource(R.string.save)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceChips(current: Appearance, onSelect: (Appearance) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            Appearance.SYSTEM to R.string.settings_appearance_system,
            Appearance.LIGHT to R.string.settings_appearance_light,
            Appearance.DARK to R.string.settings_appearance_dark,
        ).forEach { (a, label) ->
            FilterChip(selected = current == a, onClick = { onSelect(a) }, label = { Text(stringResource(label)) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RefreshIntervalChips(current: Int, onSelect: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AppSettings.REFRESH_HOUR_OPTIONS.forEach { h ->
            val label = if (h % 24 == 0) stringResource(R.string.settings_refresh_days, h / 24) else stringResource(R.string.settings_refresh_hours, h)
            FilterChip(selected = current == h, onClick = { onSelect(h) }, label = { Text(label) })
        }
    }
}

@Composable
private fun OnionSetting(current: String, onSave: (String) -> String?) {
    var text by rememberSaveable(current) { mutableStateOf(current) }
    var error by remember { mutableStateOf<String?>(null) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; error = null },
        label = { Text(stringResource(R.string.settings_onion_title)) },
        singleLine = true,
        isError = error != null,
        supportingText = { Text(error ?: stringResource(R.string.settings_onion_desc)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    if (text.trim() != current) {
        TextButton(onClick = { error = onSave(text) }) { Text(stringResource(R.string.save)) }
    }
}

@Composable
private fun ClearDataDialog(onDismiss: () -> Unit, onConfirm: (cache: Boolean, siteData: Boolean, history: Boolean) -> Unit) {
    var cache by remember { mutableStateOf(true) }
    var site by remember { mutableStateOf(true) }
    var history by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_clear_title)) },
        text = {
            Column {
                CheckRow(stringResource(R.string.settings_clear_cache), cache) { cache = it }
                CheckRow(stringResource(R.string.settings_clear_site), site) { site = it }
                CheckRow(stringResource(R.string.settings_clear_history), history) { history = it }
            }
        },
        confirmButton = {
            TextButton(enabled = cache || site || history, onClick = { onConfirm(cache, site, history) }) {
                Text(stringResource(R.string.settings_clear_confirm), color = LocalStatusColors.current.bad)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(8.dp))
        Text(label)
    }
}

@Composable
private fun Section(title: Int) {
    HorizontalDivider(Modifier.padding(top = 16.dp, bottom = 8.dp))
    Text(stringResource(title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun LinkRow(title: String, subtitle: String, onClick: () -> Unit, enabled: Boolean = true) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            val color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            Text(title, style = MaterialTheme.typography.bodyLarge, color = color)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
    }
}
