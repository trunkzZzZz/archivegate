package de.archivegate.ui.domains

import android.text.format.DateUtils
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.archivegate.R
import de.archivegate.BuildConfig
import de.archivegate.core.block.DnsBlockKind
import de.archivegate.core.model.DomainStatus
import de.archivegate.core.model.Trust
import de.archivegate.data.RefreshOutcome
import de.archivegate.data.db.DomainEntity
import de.archivegate.ui.theme.LocalStatusColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DomainsScreen(onOpenInBrowser: () -> Unit, viewModel: DomainsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var pendingUnconfirmed by remember { mutableStateOf<String?>(null) }

    val outcomeText = state.outcome?.let { outcomeMessage(it) }
    LaunchedEffect(state.outcome) {
        if (outcomeText != null) {
            snackbar.showSnackbar(outcomeText)
            viewModel.outcomeShown()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.domains_title))
                        Text(
                            text = state.lastRefreshAt?.let {
                                stringResource(R.string.domains_last_refresh, DateUtils.getRelativeTimeSpanString(it).toString())
                            } ?: stringResource(R.string.domains_never_refreshed),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    TextButton(onClick = viewModel::refresh, enabled = !state.isRefreshing) {
                        Text(stringResource(R.string.domains_refresh))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = viewModel::refresh,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            if (state.loaded && state.usable.isEmpty() && state.fraudulent.isEmpty()) {
                EmptyState(state.lastError)
            } else {
                DomainList(
                    state = state,
                    onOpen = { d -> viewModel.open(d.host); onOpenInBrowser() },
                    onSelect = { d ->
                        if (d.trust == Trust.CONFIRMED) viewModel.select(d.host) else pendingUnconfirmed = d.host
                    },
                )
            }
        }
    }

    pendingUnconfirmed?.let { host ->
        AlertDialog(
            onDismissRequest = { pendingUnconfirmed = null },
            title = { Text(stringResource(R.string.unconfirmed_dialog_title)) },
            text = { Text(stringResource(R.string.unconfirmed_dialog_text, host)) },
            confirmButton = {
                TextButton(onClick = { viewModel.select(host); pendingUnconfirmed = null }) {
                    Text(stringResource(R.string.unconfirmed_dialog_confirm), color = LocalStatusColors.current.bad)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUnconfirmed = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun outcomeMessage(outcome: RefreshOutcome): String = when (outcome) {
    is RefreshOutcome.Success ->
        if (outcome.failedSources.isEmpty()) stringResource(R.string.refresh_ok, outcome.checked, outcome.confirmed)
        else stringResource(R.string.refresh_partial, outcome.checked, outcome.failedSources.joinToString { it.label })
    is RefreshOutcome.Failure -> stringResource(R.string.refresh_failed, outcome.reason)
}

@Composable
private fun EmptyState(lastError: String?) {
    // LazyColumn statt Box, damit Pull-to-Refresh auch im leeren Zustand greift.
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(32.dp)) {
        item {
            Text(
                stringResource(R.string.domains_empty),
                modifier = Modifier.fillMaxWidth().padding(top = 96.dp),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (lastError != null) item {
            // Wikimedia lehnt Anfragen ohne Kontaktangabe ab (HTTP 403) – häufigster Erstfehler.
            val missingContact = BuildConfig.CONTACT_URL.isBlank() && "403" in lastError
            Text(
                if (missingContact) stringResource(R.string.domains_error_contact)
                else stringResource(R.string.refresh_failed, lastError),
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                textAlign = TextAlign.Center,
                color = LocalStatusColors.current.bad,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun DomainList(state: DomainsUiState, onSelect: (DomainEntity) -> Unit, onOpen: (DomainEntity) -> Unit) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            Text(
                stringResource(R.string.domains_rule_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(state.usable, key = { it.host }) { d ->
            DomainCard(d, selected = d.host == state.preferredHost, selectable = true, onSelect = { onSelect(d) }, onOpen = { onOpen(d) })
        }
        if (state.fraudulent.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.domains_section_fraud),
                    style = MaterialTheme.typography.titleSmall,
                    color = LocalStatusColors.current.bad,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            items(state.fraudulent, key = { "fraud-" + it.host }) { d ->
                DomainCard(d, selected = false, selectable = false, onSelect = {}, onOpen = null)
            }
        }
    }
}

@Composable
private fun DomainCard(d: DomainEntity, selected: Boolean, selectable: Boolean, onSelect: () -> Unit, onOpen: (() -> Unit)?) {
    var expanded by rememberSaveable(d.host) { mutableStateOf(false) }
    val colors = LocalStatusColors.current
    val border = when (d.trust) {
        Trust.FRAUDULENT -> BorderStroke(1.dp, colors.bad)
        Trust.UNCONFIRMED -> BorderStroke(1.dp, colors.warn.copy(alpha = 0.6f))
        Trust.CONFIRMED -> if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null
    }

    Card(
        onClick = { expanded = !expanded },
        border = border,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth().animateContentSize(),
    ) {
        Column(Modifier.padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectable) {
                    RadioButton(selected = selected, onClick = onSelect)
                } else {
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        d.host,
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = FontFamily.Monospace,
                        maxLines = if (expanded) 3 else 1,
                    )
                    if (selected) {
                        Text(
                            stringResource(R.string.domains_preferred),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                StatusBadge(d.status)
            }
            Column(Modifier.padding(start = 12.dp, top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val sources = d.sourceIds.joinToString(" · ") { it.label }
                    .ifEmpty { stringResource(R.string.domains_no_sources) }
                val meta = listOfNotNull(
                    stringResource(R.string.domains_sources, sources),
                    d.latencyMs?.let { stringResource(R.string.domains_latency, it.toInt()) },
                ).joinToString("   ")
                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                if (d.dnsBlock != null && d.status in setOf(DomainStatus.ONLINE, DomainStatus.SLOW)) {
                    Text(stringResource(R.string.domains_dns_block_bypassed), style = MaterialTheme.typography.bodySmall, color = colors.warn)
                }
                d.fraudReportedBy?.let {
                    Text(stringResource(R.string.domains_fraud_by, it), style = MaterialTheme.typography.bodySmall, color = colors.bad)
                }
                if (d.carriedSources.isNotEmpty()) {
                    Text(
                        stringResource(R.string.domains_carried, DomainEntity.parseSources(d.carriedSources).joinToString { it.label }),
                        style = MaterialTheme.typography.bodySmall, color = colors.neutral,
                    )
                }
                if (expanded) DomainDetails(d)
                // Öffnen nur für bestätigte, erreichbare Domains – Unbestätigte erst nach bewusster Auswahl.
                if (onOpen != null && d.trust == Trust.CONFIRMED && d.status in setOf(DomainStatus.ONLINE, DomainStatus.SLOW)) {
                    TextButton(onClick = onOpen, modifier = Modifier.align(Alignment.End)) {
                        Text(stringResource(R.string.domains_open))
                    }
                }
            }
        }
    }
}

@Composable
private fun DomainDetails(d: DomainEntity) {
    val lines = buildList {
        if (d.sourceDetails.isNotBlank()) addAll(d.sourceDetails.lines())
        d.httpCode?.let { add("HTTP $it") }
        d.tlsValid?.let { add(if (it) "TLS gültig" else "TLS ungültig") }
        d.fingerprintScore?.let { add("Seitenmerkmale: $it – ${d.fingerprintNotes.orEmpty()}") }
        d.dnsBlock?.let { add("DNS-Sperre: ${dnsBlockLabel(it)}") }
        d.pathBlock?.let { add("Pfad-Sperre: $it") }
        d.blockEvidence?.let { add("Beleg: $it") }
        d.failure?.let { add("Fehler: $it") }
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.padding(top = 8.dp).fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp)) {
            lines.forEach {
                Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

private fun dnsBlockLabel(kind: String) = when (runCatching { DnsBlockKind.valueOf(kind) }.getOrNull()) {
    DnsBlockKind.NXDOMAIN -> "Provider meldet „Domain existiert nicht“"
    DnsBlockKind.SINKHOLE -> "Provider leitet ins Leere"
    DnsBlockKind.KNOWN_BLOCK_IP -> "Provider liefert Sperrseiten-IP"
    null -> kind
}

@Composable
fun StatusBadge(status: DomainStatus) {
    val c = LocalStatusColors.current
    val (label, color) = when (status) {
        DomainStatus.ONLINE -> R.string.status_online to c.ok
        DomainStatus.SLOW -> R.string.status_slow to c.warn
        DomainStatus.BLOCKED -> R.string.status_blocked to c.bad
        DomainStatus.OFFLINE -> R.string.status_offline to c.neutral
        DomainStatus.SUSPICIOUS -> R.string.status_suspicious to c.bad
        DomainStatus.UNCONFIRMED -> R.string.status_unconfirmed to c.warn
        DomainStatus.FRAUDULENT -> R.string.status_fraudulent to c.bad
        DomainStatus.TOR_ONLY -> R.string.status_tor_only to c.tor
        DomainStatus.UNKNOWN -> R.string.status_unknown to c.neutral
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.6f)),
        modifier = Modifier.padding(start = 8.dp),
    ) {
        Text(
            stringResource(label),
            color = color,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}
