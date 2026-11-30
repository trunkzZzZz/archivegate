package de.archivegate.ui.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.archivegate.browser.BrowserTab
import de.archivegate.browser.PagePrompt
import de.archivegate.browser.PromptController
import de.archivegate.browser.TabManager
import de.archivegate.core.browser.AddressInput
import de.archivegate.core.domain.HostNormalizer
import de.archivegate.data.DomainRepository
import de.archivegate.data.db.BookmarkDao
import de.archivegate.data.db.BookmarkEntity
import de.archivegate.data.settings.SettingsRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class BrowserViewModel @Inject constructor(
    private val tabs: TabManager,
    private val bookmarks: BookmarkDao,
    private val domains: DomainRepository,
    prompts: PromptController,
    settings: SettingsRepository,
) : ViewModel() {

    val activeTab: StateFlow<BrowserTab?> = tabs.activeTab
    val allTabs: StateFlow<List<BrowserTab>> = tabs.tabs
    val prompt: StateFlow<PagePrompt?> = prompts.current

    val homeHost: StateFlow<String?> = settings.settings.map { it.preferredHost }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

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
            tabs.newTab()
            homeHost.value?.let { tabs.open(HostNormalizer.canonicalUrl(it)) }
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
