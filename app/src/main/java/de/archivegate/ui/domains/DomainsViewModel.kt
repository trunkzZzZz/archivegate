package de.archivegate.ui.domains

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.archivegate.browser.TabManager
import de.archivegate.core.domain.HostNormalizer
import de.archivegate.core.model.DomainStatus
import de.archivegate.core.model.Trust
import de.archivegate.data.DomainRepository
import de.archivegate.data.RefreshOutcome
import de.archivegate.data.db.DomainEntity
import de.archivegate.data.settings.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DomainsUiState(
    val usable: List<DomainEntity> = emptyList(),
    val fraudulent: List<DomainEntity> = emptyList(),
    val preferredHost: String? = null,
    val lastRefreshAt: Long? = null,
    val isRefreshing: Boolean = false,
    val outcome: RefreshOutcome? = null,
    /** Letzter Fehlschlag – bleibt sichtbar, bis eine Aktualisierung gelingt (Snackbar verschwindet). */
    val lastError: String? = null,
    val loaded: Boolean = false,
)

@HiltViewModel
class DomainsViewModel @Inject constructor(
    private val repository: DomainRepository,
    private val tabs: TabManager,
    settings: SettingsRepository,
) : ViewModel() {

    private val refreshing = MutableStateFlow(false)
    private val outcome = MutableStateFlow<RefreshOutcome?>(null)
    private val lastError = MutableStateFlow<String?>(null)

    val state: StateFlow<DomainsUiState> = combine(
        repository.domains, settings.settings, refreshing, outcome, lastError,
    ) { domains, s, isRefreshing, lastOutcome, error ->
        val (fraud, rest) = domains.partition { it.trust == Trust.FRAUDULENT }
        DomainsUiState(
            usable = rest.sortedWith(displayOrder(s.preferredHost)),
            fraudulent = fraud.sortedBy { it.host },
            preferredHost = s.preferredHost,
            lastRefreshAt = s.lastRefreshAt,
            isRefreshing = isRefreshing,
            outcome = lastOutcome,
            lastError = error,
            loaded = true,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DomainsUiState())

    init {
        // Erster Start: nicht auf den Worker warten.
        viewModelScope.launch { if (repository.isEmpty()) refresh() }
    }

    fun refresh() {
        if (refreshing.value) return
        viewModelScope.launch {
            refreshing.value = true
            try {
                val result = repository.refresh()
                lastError.value = (result as? RefreshOutcome.Failure)?.reason
                outcome.value = result
            } finally {
                refreshing.value = false
            }
        }
    }

    fun select(host: String) {
        viewModelScope.launch { repository.selectPreferred(host) }
    }

    fun open(host: String) = tabs.launchOpen(HostNormalizer.canonicalUrl(host))

    fun outcomeShown() {
        outcome.value = null
    }

    private fun displayOrder(preferred: String?) = compareBy<DomainEntity>(
        { it.host != preferred },
        { it.trust.ordinal },
        { STATUS_ORDER.indexOf(it.status) },
        { it.latencyMs ?: Long.MAX_VALUE },
        { it.host },
    )

    companion object {
        private val STATUS_ORDER = listOf(
            DomainStatus.ONLINE, DomainStatus.SLOW, DomainStatus.TOR_ONLY, DomainStatus.BLOCKED,
            DomainStatus.UNKNOWN, DomainStatus.OFFLINE, DomainStatus.SUSPICIOUS,
            DomainStatus.UNCONFIRMED, DomainStatus.FRAUDULENT,
        )
    }
}
