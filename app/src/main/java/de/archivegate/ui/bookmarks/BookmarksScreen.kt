package de.archivegate.ui.bookmarks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.archivegate.R
import de.archivegate.browser.TabManager
import de.archivegate.data.db.BookmarkDao
import de.archivegate.data.db.BookmarkEntity
import de.archivegate.data.db.HistoryDao
import de.archivegate.data.db.HistoryEntity
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class BookmarksViewModel @Inject constructor(
    private val bookmarks: BookmarkDao,
    private val history: HistoryDao,
    private val tabs: TabManager,
) : ViewModel() {
    val bookmarkList: StateFlow<List<BookmarkEntity>> = bookmarks.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val historyList: StateFlow<List<HistoryEntity>> = history.observeRecent()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val privateMode: StateFlow<Boolean> = tabs.privateMode

    fun open(url: String) = tabs.launchOpen(url)
    fun delete(url: String) = viewModelScope.launch { bookmarks.deleteByUrl(url) }
    fun clearHistory() = viewModelScope.launch { history.clear() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarksScreen(onOpened: () -> Unit, viewModel: BookmarksViewModel = hiltViewModel()) {
    val bookmarks by viewModel.bookmarkList.collectAsStateWithLifecycle()
    val history by viewModel.historyList.collectAsStateWithLifecycle()
    val privateMode by viewModel.privateMode.collectAsStateWithLifecycle()

    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.bookmarks_title)) }) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (bookmarks.isEmpty()) {
                item { Hint(stringResource(R.string.bookmarks_empty)) }
            }
            items(bookmarks, key = { "b" + it.id }) { b ->
                LinkRow(b.title, b.url, onClick = { viewModel.open(b.url); onOpened() }) {
                    IconButton(onClick = { viewModel.delete(b.url) }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                }
            }
            item {
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.history_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    if (history.isNotEmpty()) TextButton(onClick = { viewModel.clearHistory() }) { Text(stringResource(R.string.delete)) }
                }
                if (privateMode) Hint(stringResource(R.string.history_private_hint))
            }
            items(history, key = { "h" + it.id }) { h ->
                LinkRow(h.title.ifBlank { h.url }, h.url, onClick = { viewModel.open(h.url); onOpened() })
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(16.dp),
    )
}

@Composable
private fun LinkRow(title: String, url: String, onClick: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(url, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}
