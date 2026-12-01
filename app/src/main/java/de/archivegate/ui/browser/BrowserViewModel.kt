package de.archivegate.ui.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.archivegate.browser.BlockedNavigation
import de.archivegate.browser.BlockerExtension
import de.archivegate.browser.BrowserTab
import de.archivegate.browser.NavigationBlocks
import de.archivegate.browser.PagePrompt
import de.archivegate.browser.PromptController
import de.archivegate.browser.TabManager
import de.archivegate.core.browser.AddressInput
import de.archivegate.core.domain.HostNormalizer
import de.archivegate.core.model.Trust
import de.archivegate.core.net.NetworkTier
import de.archivegate.net.NetStatus
import de.archivegate.net.NetworkController
import de.archivegate.net.NetworkState
import de.archivegate.data.DomainRepository
import de.archivegate.data.db.BookmarkDao
import de.archivegate.data.db.BookmarkEntity
import de.archivegate.data.settings.SettingsRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoSession
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class BrowserViewModel @Inject constructor(
    private val tabs: TabManager,
    private val bookmarks: BookmarkDao,
    private val domains: DomainRepository,
    network: NetworkController,
    prompts: PromptController,
    private val settings: SettingsRepository,
    private val blocker: BlockerExtension,
    blocks: NavigationBlocks,
) : ViewModel() {

    // --- Werbeblocker (uBlock Origin) ---
    val blockerEnabled: StateFlow<Boolean> = settings.settings.map { it.blockerEnabled }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val blockerPopup: StateFlow<GeckoSession?> = blocker.popup
    val blockedNavigations: SharedFlow<BlockedNavigation> = blocks.events

    fun openBlockerPopup() = blocker.openPopup()
    fun closeBlockerPopup() = blocker.closePopup()
    fun openBlockerDashboard() = blocker.openDashboard()
    fun setBlockerEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.setBlockerEnabled(enabled) }
    }

    /** Vom Redirect-/Pop-up-Blocker verhindertes Ziel bewusst öffnen (direkte Navigation). */
    fun openBlocked(nav: BlockedNavigation) =
        tabs.launchOpen(nav.url, newTab = nav.kind == BlockedNavigation.Kind.POPUP)

    val activeTab: StateFlow<BrowserTab?> = tabs.activeTab
    val allTabs: StateFlow<List<BrowserTab>> = tabs.tabs
    val prompt: StateFlow<PagePrompt?> = prompts.current
    val networkState: StateFlow<NetworkState> = network.state

    /**
     * Startseite: bevorzugte Domain – bei aktivem Tor eine bekannte, nicht als Betrug
     * gemeldete .onion-Adresse (selbstauthentifizierend, kein Exit-Knoten nötig).
     */
    val homeHost: StateFlow<String?> = combine(
        settings.settings.map { it.preferredHost },
        network.state.map { it.tier == NetworkTier.TOR && it.status == NetStatus.READY }.distinctUntilChanged(),
        domains.domains,
    ) { preferred, torReady, all ->
        val onion = all.firstOrNull { it.isOnion && it.trust != Trust.FRAUDULENT }?.host
        if (torReady && onion != null) onion else preferred
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val isBookmarked: StateFlow<Boolean> = tabs.activeTab
        .flatMapLatest { tab -> tab?.state?.map { it.url } ?: flowOf("") }
        .distinctUntilChanged()
        .flatMapLatest { url -> if (url.startsWith("http")) bookmarks.observeIsBookmarked(url) else flowOf(false) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    init {
        // Erster Start direkt im Browser: Domain-Finder anstoßen, falls noch nichts bekannt ist.
        viewModelScope.launch { if (domains.isEmpty()) domains.refresh() }
        // Sobald eine bevorzugte Domain feststeht und kein Tab offen ist: Startseite laden.
        viewModelScope.launch {
            val host = homeHost.first { it != null }!!
            if (tabs.tabs.value.isEmpty()) tabs.open(HostNormalizer.canonicalUrl(host))
        }
    }

    /** @return false, wenn die Eingabe nicht verwertbar ist (z. B. Suche ohne bekannte Domain). */
    fun submit(input: String): Boolean {
        val url = AddressInput.resolve(input, homeHost.value) ?: return false
        viewModelScope.launch { tabs.open(url) }
        return true
    }

    fun goHome() {
        val host = homeHost.value ?: return
        viewModelScope.launch { tabs.open(HostNormalizer.canonicalUrl(host)) }
    }

    fun back() = activeTab.value?.session?.value?.goBack()
    fun forward() = activeTab.value?.session?.value?.goForward()
    fun reload() = activeTab.value?.session?.value?.reload()
    fun stop() = activeTab.value?.session?.value?.stop()

    fun newTab() {
        viewModelScope.launch {
            tabs.newTab(url = homeHost.value?.let(HostNormalizer::canonicalUrl))
        }
    }

    fun selectTab(id: Long) = tabs.select(id)
    fun closeTab(id: Long) = tabs.close(id)

    fun closeAllAndClear() = tabs.closeAll(clearData = true)

    fun toggleBookmark() {
        val state = activeTab.value?.state?.value ?: return
        if (!state.url.startsWith("http")) return
        viewModelScope.launch {
            if (isBookmarked.value) bookmarks.deleteByUrl(state.url)
            else bookmarks.insert(BookmarkEntity(url = state.url, title = state.title.ifBlank { state.url }, createdAt = System.currentTimeMillis()))
        }
    }
}
