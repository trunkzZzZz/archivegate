package de.archivegate.ui.downloads

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.archivegate.R
import de.archivegate.data.db.DownloadEntity
import de.archivegate.data.db.DownloadState
import de.archivegate.downloads.DownloadController
import de.archivegate.downloads.formatBytes
import de.archivegate.ui.theme.LocalStatusColors
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val controller: DownloadController,
) : ViewModel() {
    val downloads: StateFlow<List<DownloadEntity>> = controller.downloads
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun cancel(id: String) = controller.cancel(id)
    fun remove(id: String) = controller.remove(id)
    fun clearFinished() = controller.clearFinished()
    fun openIntent(d: DownloadEntity): Intent? = controller.openIntent(d)
    fun shareIntent(d: DownloadEntity): Intent? = controller.shareIntent(d)

    /** Neuer Standardordner (über "Ordner ändern"). */
    fun changeFolder(tree: Uri) {
        viewModelScope.launch { controller.changeFolder(tree) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    onChangeFolder: () -> Unit,
    onMessage: (String) -> Unit,
    viewModel: DownloadsViewModel = hiltViewModel(),
) {
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val noApp = stringResource(R.string.downloads_no_app)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.downloads_title)) },
                actions = {
                    // Symbole statt Textknöpfen: sonst bricht der Titel auf schmalen Displays um.
                    IconButton(onClick = onChangeFolder) {
                        Icon(Icons.Default.FolderOpen, stringResource(R.string.downloads_change_folder))
                    }
                    IconButton(onClick = viewModel::clearFinished) {
                        Icon(Icons.Default.CleaningServices, stringResource(R.string.downloads_clear_finished))
                    }
                },
            )
        },
    ) { padding ->
        if (downloads.isEmpty()) {
            Text(
                stringResource(R.string.downloads_empty),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxSize().padding(padding).padding(top = 96.dp),
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                items(downloads, key = { it.id }) { d ->
                    DownloadCard(
                        d,
                        onOpen = {
                            val intent = viewModel.openIntent(d) ?: return@DownloadCard
                            try {
                                context.startActivity(Intent.createChooser(intent, d.fileName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            } catch (e: ActivityNotFoundException) {
                                onMessage(noApp)
                            }
                        },
                        onShare = {
                            val intent = viewModel.shareIntent(d) ?: return@DownloadCard
                            try {
                                context.startActivity(intent)
                            } catch (e: ActivityNotFoundException) {
                                onMessage(noApp)
                            }
                        },
                        onCancel = { viewModel.cancel(d.id) },
                        onRemove = { viewModel.remove(d.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadCard(
    d: DownloadEntity,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = LocalStatusColors.current
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(d.fileName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (d.state == DownloadState.RUNNING) {
                val total = d.totalBytes
                if (total != null && total > 0) {
                    LinearProgressIndicator(progress = { (d.downloadedBytes.toFloat() / total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            val (stateText, stateColor) = when (d.state) {
                DownloadState.AWAITING_LOCATION -> stringResource(R.string.downloads_state_waiting) to colors.warn
                DownloadState.RUNNING -> stringResource(R.string.downloads_state_running) to MaterialTheme.colorScheme.primary
                DownloadState.COMPLETED -> stringResource(R.string.downloads_state_completed) to colors.ok
                DownloadState.FAILED -> stringResource(R.string.downloads_state_failed, d.error.orEmpty()) to colors.bad
                DownloadState.CANCELLED -> stringResource(R.string.downloads_state_cancelled) to colors.neutral
            }
            val size = when {
                d.state == DownloadState.COMPLETED -> formatBytes(d.totalBytes ?: d.downloadedBytes)
                d.totalBytes != null -> "${formatBytes(d.downloadedBytes)} / ${formatBytes(d.totalBytes)}"
                else -> formatBytes(d.downloadedBytes)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$size · ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stateText, style = MaterialTheme.typography.bodySmall, color = stateColor, modifier = Modifier.weight(1f))
                when (d.state) {
                    DownloadState.RUNNING, DownloadState.AWAITING_LOCATION ->
                        TextButton(onClick = onCancel) { Text(stringResource(R.string.downloads_cancel)) }
                    DownloadState.COMPLETED -> {
                        IconButton(onClick = onRemove) { Icon(Icons.Outlined.Delete, stringResource(R.string.downloads_remove)) }
                        IconButton(onClick = onShare) { Icon(Icons.Default.Share, stringResource(R.string.downloads_share)) }
                        TextButton(onClick = onOpen) { Text(stringResource(R.string.downloads_open)) }
                    }
                    else -> TextButton(onClick = onRemove) { Text(stringResource(R.string.downloads_remove)) }
                }
            }
        }
    }
}
