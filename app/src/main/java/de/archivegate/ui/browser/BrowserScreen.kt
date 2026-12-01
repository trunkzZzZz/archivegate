package de.archivegate.ui.browser

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.Switch
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import de.archivegate.browser.BlockedNavigation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.archivegate.R
import de.archivegate.browser.BrowserTab
import de.archivegate.browser.TabState
import de.archivegate.ui.network.NetworkPanel
import de.archivegate.ui.network.NetworkStatusBar
import de.archivegate.ui.theme.LocalStatusColors
import kotlinx.coroutines.flow.MutableStateFlow
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

@Composable
fun BrowserScreen(
    onShowDomains: () -> Unit,
    onMessage: (String) -> Unit,
    /** Snackbar mit Aktion: (Text, Aktions-Label, Aktion). */
    onAction: (String, String, () -> Unit) -> Unit,
    viewModel: BrowserViewModel = hiltViewModel(),
) {
    val tab by viewModel.activeTab.collectAsStateWithLifecycle()
    val tabs by viewModel.allTabs.collectAsStateWithLifecycle()
    val homeHost by viewModel.homeHost.collectAsStateWithLifecycle()
    val bookmarked by viewModel.isBookmarked.collectAsStateWithLifecycle()
    val prompt by viewModel.prompt.collectAsStateWithLifecycle()

    val emptyState = remember { MutableStateFlow(TabState()) }
    val state by (tab?.state ?: emptyState).collectAsStateWithLifecycle()
    val session = tab?.session?.collectAsStateWithLifecycle()?.value

    val network by viewModel.networkState.collectAsStateWithLifecycle()
    var showTabs by remember { mutableStateOf(false) }
    var showNetwork by remember { mutableStateOf(false) }
    val closedAllMessage = stringResource(R.string.browser_closed_all)
    val blockerEnabled by viewModel.blockerEnabled.collectAsStateWithLifecycle()
    val blockerPopup by viewModel.blockerPopup.collectAsStateWithLifecycle()

    val context = LocalContext.current
    LaunchedEffect(Unit) {
        viewModel.blockedNavigations.collect { nav ->
            val text = when (nav.kind) {
                BlockedNavigation.Kind.REDIRECT -> context.getString(R.string.blocker_redirect_blocked, nav.host)
                BlockedNavigation.Kind.POPUP -> context.getString(R.string.blocker_popup_blocked, nav.host)
            }
            onAction(text, context.getString(R.string.blocker_open_anyway)) { viewModel.openBlocked(nav) }
        }
    }

    BackHandler(enabled = state.canGoBack) { viewModel.back() }

    Column(Modifier.fillMaxSize()) {
        BrowserToolbar(
            state = state,
            isPrivate = tab?.isPrivate ?: true,
            tabCount = tabs.size,
            bookmarked = bookmarked,
            onSubmit = viewModel::submit,
            onBack = viewModel::back,
            onForward = viewModel::forward,
            onReloadOrStop = { if (state.isLoading) viewModel.stop() else viewModel.reload() },
            onHome = viewModel::goHome,
            onToggleBookmark = viewModel::toggleBookmark,
            onShowTabs = { showTabs = true },
            onNewTab = viewModel::newTab,
            onCloseAll = { viewModel.closeAllAndClear(); onMessage(closedAllMessage) },
            blockerEnabled = blockerEnabled,
            onToggleBlocker = { viewModel.setBlockerEnabled(!blockerEnabled) },
            onBlockerSettings = viewModel::openBlockerDashboard,
        )
        NetworkStatusBar(network, onClick = { showNetwork = true }) {
            BlockerChip(
                count = state.blockedCount,
                enabled = blockerEnabled,
                onClick = viewModel::openBlockerPopup,
            )
        }
        Box(Modifier.fillMaxWidth().height(3.dp)) {
            if (state.isLoading) {
                LinearProgressIndicator(
                    progress = { (state.progress.coerceIn(5, 100)) / 100f },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (session != null) {
                GeckoViewHost(session, Modifier.fillMaxSize())
            } else {
                BrowserHome(hasHome = homeHost != null, onShowDomains = onShowDomains, onNewTab = viewModel::newTab)
            }
        }
    }

    if (showTabs) {
        TabsSheet(
            tabs = tabs,
            activeId = tab?.id,
            onSelect = { viewModel.selectTab(it); showTabs = false },
            onClose = viewModel::closeTab,
            onNewTab = { viewModel.newTab(); showTabs = false },
            onDismiss = { showTabs = false },
        )
    }

    if (showNetwork) NetworkPanel(onDismiss = { showNetwork = false })
    blockerPopup?.let { BlockerPopupSheet(it, onDismiss = viewModel::closeBlockerPopup) }

    prompt?.let { PromptDialog(it) }
}

@Composable
private fun GeckoViewHost(session: GeckoSession, modifier: Modifier) {
    val background = MaterialTheme.colorScheme.background.toArgb()
    AndroidView(
        modifier = modifier,
        factory = { context -> GeckoView(context).apply { coverUntilFirstPaint(background) } },
        update = { view ->
            if (view.session !== session) {
                if (view.session != null) view.releaseSession()
                view.setSession(session)
            }
        },
        // Session gehört dem TabManager, nicht der View – nur lösen, nicht schließen.
        onRelease = { view -> view.releaseSession() },
    )
}

@Composable
private fun BrowserToolbar(
    state: TabState,
    isPrivate: Boolean,
    tabCount: Int,
    bookmarked: Boolean,
    onSubmit: (String) -> Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReloadOrStop: () -> Unit,
    onHome: () -> Unit,
    onToggleBookmark: () -> Unit,
    onShowTabs: () -> Unit,
    onNewTab: () -> Unit,
    onCloseAll: () -> Unit,
    blockerEnabled: Boolean,
    onToggleBlocker: () -> Unit,
    onBlockerSettings: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, enabled = state.canGoBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.browser_back))
            }
            AddressField(
                url = state.url,
                isSecure = state.isSecure,
                bookmarked = bookmarked,
                canBookmark = state.url.startsWith("http"),
                onSubmit = onSubmit,
                onToggleBookmark = onToggleBookmark,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onReloadOrStop) {
                if (state.isLoading) Icon(Icons.Default.Close, stringResource(R.string.browser_stop))
                else Icon(Icons.Default.Refresh, stringResource(R.string.browser_reload))
            }
            TabCounter(tabCount, isPrivate, onShowTabs)
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Default.MoreVert, stringResource(R.string.browser_menu))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_forward)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowForward, null) },
                        enabled = state.canGoForward,
                        onClick = { menuOpen = false; onForward() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_home)) },
                        leadingIcon = { Icon(Icons.Default.Home, null) },
                        onClick = { menuOpen = false; onHome() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_new_tab)) },
                        leadingIcon = { Icon(Icons.Default.Add, null) },
                        onClick = { menuOpen = false; onNewTab() },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.blocker_menu_toggle)) },
                        leadingIcon = { Icon(Icons.Default.Shield, null) },
                        trailingIcon = { Switch(checked = blockerEnabled, onCheckedChange = null) },
                        onClick = { menuOpen = false; onToggleBlocker() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.blocker_menu_settings)) },
                        leadingIcon = { Icon(Icons.Default.Tune, null) },
                        enabled = blockerEnabled,
                        onClick = { menuOpen = false; onBlockerSettings() },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_close_all)) },
                        leadingIcon = { Icon(Icons.Default.DeleteSweep, null, tint = LocalStatusColors.current.bad) },
                        onClick = { menuOpen = false; onCloseAll() },
                    )
                }
            }
        }
    }
}

@Composable
private fun AddressField(
    url: String,
    isSecure: Boolean?,
    bookmarked: Boolean,
    canBookmark: Boolean,
    onSubmit: (String) -> Boolean,
    onToggleBookmark: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Zwei getrennte Modi statt Textaustausch im Fokus-Callback: Würde der Feldinhalt beim
    // Fokuswechsel ersetzt, kennt die Tastatur noch den alten Text/Cursor und fügt dort ein.
    var editing by remember { mutableStateOf(false) }
    var hadFocus by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf(TextFieldValue("")) }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val colors = LocalStatusColors.current

    fun startEditing() {
        value = TextFieldValue(url, TextRange(0, url.length))
        hadFocus = false
        editing = true
    }

    LaunchedEffect(editing) {
        if (editing) focusRequester.requestFocus()
    }
    BackHandler(enabled = editing) { focusManager.clearFocus() }

    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = modifier.height(40.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, end = 2.dp)) {
            when (isSecure) {
                true -> Icon(Icons.Default.Lock, stringResource(R.string.browser_secure), Modifier.size(16.dp), tint = colors.ok)
                false -> Icon(Icons.Default.LockOpen, stringResource(R.string.browser_insecure), Modifier.size(16.dp), tint = colors.warn)
                null -> Unit
            }
            Spacer(Modifier.width(6.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (!editing) {
                    // Anzeigemodus: kompakte URL (ohne https://), Tippen startet die Bearbeitung.
                    val shown = displayUrl(url)
                    Text(
                        shown.ifEmpty { stringResource(R.string.browser_address_hint) },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (shown.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxSize().clickable { startEditing() }.wrapContentHeight(),
                    )
                } else {
                    BasicTextField(
                        value = value,
                        onValueChange = { value = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                        keyboardActions = KeyboardActions(onGo = {
                            if (onSubmit(value.text)) focusManager.clearFocus()
                        }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .onFocusChanged { f ->
                                // Der erste Callback meldet "nicht fokussiert", bevor requestFocus greift.
                                if (f.isFocused) hadFocus = true else if (hadFocus) editing = false
                            },
                    )
                }
            }
            if (canBookmark && !editing) {
                IconButton(onClick = onToggleBookmark, modifier = Modifier.size(36.dp)) {
                    if (bookmarked) {
                        Icon(Icons.Default.Star, stringResource(R.string.browser_bookmark_remove), tint = colors.warn)
                    } else {
                        Icon(Icons.Default.StarBorder, stringResource(R.string.browser_bookmark_add))
                    }
                }
            }
        }
    }
}

private fun displayUrl(url: String): String =
    if (url == "about:blank") "" else url.removePrefix("https://").removePrefix("www.").removeSuffix("/")

@Composable
private fun TabCounter(count: Int, isPrivate: Boolean, onClick: () -> Unit) {
    val color = if (isPrivate) LocalStatusColors.current.tor else MaterialTheme.colorScheme.onSurface
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(40.dp).clickable(onClick = onClick),
    ) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            border = BorderStroke(1.5.dp, color),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.size(24.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(if (count > 99) "99+" else count.toString(), style = MaterialTheme.typography.labelMedium, color = color, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TabsSheet(
    tabs: List<BrowserTab>,
    activeId: Long?,
    onSelect: (Long) -> Unit,
    onClose: (Long) -> Unit,
    onNewTab: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.browser_tabs), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = onNewTab) {
                Icon(Icons.Default.Add, null)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.browser_new_tab))
            }
        }
        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(tabs, key = { it.id }) { t ->
                val s by t.state.collectAsStateWithLifecycle()
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (t.id == activeId) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().clickable { onSelect(t.id) },
                ) {
                    Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                s.title.ifBlank { displayUrl(s.url).ifBlank { stringResource(R.string.browser_new_tab) } },
                                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                displayUrl(s.url), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { onClose(t.id) }) {
                            Icon(Icons.Default.Close, stringResource(R.string.browser_close_tab))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun BrowserHome(hasHome: Boolean, onShowDomains: () -> Unit, onNewTab: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (hasHome) {
            Button(onClick = onNewTab) { Text(stringResource(R.string.browser_new_tab)) }
        } else {
            Text(stringResource(R.string.browser_no_home_title), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.browser_no_home_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onShowDomains) { Text(stringResource(R.string.browser_show_domains)) }
        }
    }
}


/** Zähler blockierter Anfragen der aktuellen Seite; Tippen öffnet das uBO-Popup. */
@Composable
private fun BlockerChip(count: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalStatusColors.current
    val tint = if (enabled) colors.ok else colors.neutral
    val label = when {
        !enabled -> stringResource(R.string.blocker_chip_off)
        count.isBlank() -> "0"
        else -> count
    }
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp)
            .semantics { contentDescription = "Werbeblocker: $label" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Shield, null, tint = tint, modifier = Modifier.size(14.dp))
        Text(label, color = tint, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 4.dp))
    }
}

/** uBO-Popup (Zähler, Website-Ausnahme, Pop-up-/Element-Schalter) als Bottom Sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BlockerPopupSheet(session: GeckoSession, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // Kein Wischen zum Schließen über der Webansicht – das Popup scrollt selbst.
        sheetGesturesEnabled = false,
    ) {
        GeckoViewHost(session, Modifier.fillMaxWidth().height(520.dp))
        TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).padding(8.dp)) {
            Text(stringResource(R.string.close))
        }
    }
}
