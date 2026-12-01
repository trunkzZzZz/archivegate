package de.archivegate.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.archivegate.BuildConfig
import de.archivegate.browser.TabManager
import de.archivegate.core.net.DohResolver
import de.archivegate.core.settings.SettingsInput
import de.archivegate.data.settings.AppSettings
import de.archivegate.data.settings.Appearance
import de.archivegate.data.settings.SettingsRepository
import de.archivegate.net.NetworkController
import de.archivegate.net.NetworkState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val tabs: TabManager,
    network: NetworkController,
) : ViewModel() {

    val state: StateFlow<AppSettings> = settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val networkState: StateFlow<NetworkState> = network.state

    val appVersion: String = BuildConfig.VERSION_NAME
    val contactConfigured: Boolean = BuildConfig.CONTACT_URL.isNotBlank()

    /** Fertiger Anbieter sofort; "Eigene URL" erst, wenn eine gültige Adresse gespeichert wird. */
    fun selectResolver(resolver: DohResolver) {
        if (resolver == DohResolver.CUSTOM) return
        viewModelScope.launch { settings.setDohResolver(resolver, state.value.customDohUrl) }
    }

    /** @return Fehlermeldung oder null bei Erfolg. */
    fun saveCustomDoh(input: String): String? = when (val r = SettingsInput.dohUrl(input)) {
        is SettingsInput.Result.Invalid -> r.reason
        is SettingsInput.Result.Ok -> {
            viewModelScope.launch { settings.setDohResolver(DohResolver.CUSTOM, r.value) }
            null
        }
    }

    fun setRefreshInterval(hours: Int) {
        viewModelScope.launch { settings.setRefreshIntervalHours(hours) }
    }

    /** @return Fehlermeldung oder null bei Erfolg (leer = Adresse entfernen). */
    fun saveOnion(input: String): String? = when (val r = SettingsInput.onionAddress(input)) {
        is SettingsInput.Result.Invalid -> r.reason
        is SettingsInput.Result.Ok -> {
            viewModelScope.launch { settings.setOnionSeed(r.value) }
            null
        }
    }

    fun setAppearance(appearance: Appearance) {
        viewModelScope.launch { settings.setAppearance(appearance) }
    }

    fun setRememberArchiveCheck(enabled: Boolean) {
        viewModelScope.launch {
            settings.setRememberArchiveCheck(enabled)
            if (!enabled) tabs.forgetArchiveCheck()
        }
    }

    fun setPrivateMode(enabled: Boolean) {
        viewModelScope.launch { settings.setPrivateMode(enabled) }
    }

    fun setBlockerEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.setBlockerEnabled(enabled) }
    }

    fun openBlockerDashboard(onOpened: () -> Unit, onFailed: () -> Unit) {
        viewModelScope.launch { if (tabs.openBlockerDashboard()) onOpened() else onFailed() }
    }

    fun clearData(cache: Boolean, siteData: Boolean, history: Boolean, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = runCatching { tabs.clearData(cache, siteData, history) }.isSuccess
            onDone(ok)
        }
    }
}
