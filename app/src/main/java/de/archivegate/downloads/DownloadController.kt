package de.archivegate.downloads

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import dagger.hilt.android.qualifiers.ApplicationContext
import de.archivegate.core.browser.DownloadNames
import de.archivegate.data.db.DownloadDao
import de.archivegate.data.db.DownloadEntity
import de.archivegate.data.db.DownloadState
import de.archivegate.data.settings.SettingsRepository
import de.archivegate.di.ApplicationScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.mozilla.geckoview.WebResponse
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Nimmt Downloads von GeckoView entgegen (ContentDelegate.onExternalResponse) und schreibt
 * sie per Storage Access Framework in den vom Nutzer gewählten Ordner.
 *
 * Der Antwort-Stream lebt nur im Speicher dieses Prozesses; ein Vordergrund-Service hält
 * den Prozess am Leben, solange Downloads laufen. Nach einem Prozess-Tod werden laufende
 * Einträge als "unterbrochen" markiert – fortsetzen kann man sie nicht.
 */
@Singleton
class DownloadController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: DownloadDao,
    private val settings: SettingsRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val pendingBodies = ConcurrentHashMap<String, InputStream>()
    private val jobs = ConcurrentHashMap<String, Job>()

    /** Download wartet auf die Ordnerauswahl – die UI startet daraufhin den SAF-Picker. */
    private val _locationRequest = MutableStateFlow<String?>(null)
    val locationRequest: StateFlow<String?> = _locationRequest.asStateFlow()

    val downloads: Flow<List<DownloadEntity>> = dao.observeAll()

    init {
        scope.launch { dao.failInterrupted("unterbrochen (App wurde beendet)") }
    }

    /** Aufruf aus GeckoView (Main-Thread). */
    fun onExternalResponse(response: WebResponse) {
        val body = response.body
        if (body == null) {
            Log.w(TAG, "Download ohne Body: ${response.uri}")
            return
        }
        // Der Nutzer braucht ggf. Zeit für die Ordnerauswahl.
        response.setReadTimeoutMillis(TimeUnit.MINUTES.toMillis(5))

        val headers = response.headers.mapKeys { it.key.lowercase() }
        val mime = headers["content-type"]?.substringBefore(';')?.trim()?.lowercase()
            ?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        val name = DownloadNames.fromResponse(response.uri, headers["content-disposition"], mime) {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(it)
        }
        val entity = DownloadEntity(
            id = UUID.randomUUID().toString(),
            url = response.uri,
            fileName = name,
            mimeType = mime,
            documentUri = null,
            totalBytes = headers["content-length"]?.toLongOrNull()?.takeIf { it > 0 },
            downloadedBytes = 0,
            state = DownloadState.AWAITING_LOCATION,
            error = null,
            createdAt = System.currentTimeMillis(),
            finishedAt = null,
        )
        pendingBodies[entity.id] = body
        scope.launch {
            dao.upsert(entity)
            val tree = settings.settings.first().downloadTreeUri?.let(Uri::parse)
            if (tree != null && hasPermission(tree)) start(entity.id, tree) else _locationRequest.value = entity.id
        }
    }

    /** Ergebnis des SAF-Pickers. `null` = abgebrochen. */
    fun onLocationChosen(tree: Uri?) {
        val waitingId = _locationRequest.value ?: return
        _locationRequest.value = null
        scope.launch {
            if (tree == null) {
                cancel(waitingId)
                return@launch
            }
            context.contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            settings.setDownloadTreeUri(tree.toString())
            // Alle wartenden Downloads in den neuen Ordner schreiben.
            pendingBodies.keys.filter { !jobs.containsKey(it) }.forEach { start(it, tree) }
        }
    }

    fun cancel(id: String) {
        jobs.remove(id)?.cancel()
        pendingBodies.remove(id)?.let { runCatching { it.close() } }
        scope.launch {
            dao.get(id)?.let { d ->
                if (d.state == DownloadState.RUNNING || d.state == DownloadState.AWAITING_LOCATION) {
                    d.documentUri?.let { deleteDocument(Uri.parse(it)) }
                    dao.upsert(d.copy(state = DownloadState.CANCELLED, finishedAt = System.currentTimeMillis()))
                }
            }
        }
    }

    fun remove(id: String) = scope.launch { dao.delete(id) }

    fun clearFinished() = scope.launch { dao.clearFinished() }

    /** Intent zum Öffnen einer fertigen Datei mit einer passenden App. */
    fun openIntent(d: DownloadEntity): Intent? {
        val uri = d.documentUri?.let(Uri::parse) ?: return null
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, d.mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun hasPermission(tree: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }

    private fun start(id: String, tree: Uri) {
        val body = pendingBodies[id] ?: return
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
        jobs[id] = scope.launch(Dispatchers.IO) {
            val initial = dao.get(id) ?: return@launch
            var target: Uri? = null
            try {
                val dir = DocumentFile.fromTreeUri(context, tree) ?: error("Ordner nicht verfügbar")
                val file = dir.createFile(initial.mimeType, initial.fileName) ?: error("Datei konnte nicht angelegt werden")
                target = file.uri
                dao.upsert(initial.copy(state = DownloadState.RUNNING, documentUri = file.uri.toString(), fileName = file.name ?: initial.fileName))

                var written = 0L
                var lastReport = 0L
                context.contentResolver.openOutputStream(file.uri, "w").use { out ->
                    requireNotNull(out) { "Ausgabestrom nicht verfügbar" }
                    body.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (isActive) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            written += n
                            val now = System.nanoTime()
                            if (now - lastReport > 500_000_000) {
                                dao.updateProgress(id, written)
                                lastReport = now
                            }
                        }
                    }
                }
                if (!isActive) throw CancellationException()
                val done = dao.get(id) ?: return@launch
                dao.upsert(
                    done.copy(
                        state = DownloadState.COMPLETED, downloadedBytes = written,
                        totalBytes = done.totalBytes ?: written, finishedAt = System.currentTimeMillis(),
                    ),
                )
            } catch (e: CancellationException) {
                target?.let(::deleteDocument)
                throw e
            } catch (e: Exception) {
                target?.let(::deleteDocument)
                // Abbruch durch den Nutzer schließt den Stream -> IOException statt CancellationException.
                if (!isActive) return@launch
                Log.w(TAG, "Download fehlgeschlagen: ${initial.url}", e)
                dao.get(id)?.let {
                    dao.upsert(it.copy(state = DownloadState.FAILED, error = e.message ?: e::class.simpleName, finishedAt = System.currentTimeMillis()))
                }
            } finally {
                pendingBodies.remove(id)
                jobs.remove(id)
            }
        }
    }

    private fun deleteDocument(uri: Uri) {
        runCatching { DocumentFile.fromSingleUri(context, uri)?.delete() }
    }

    val hasActiveDownloads: Boolean get() = jobs.isNotEmpty()

    companion object {
        private const val TAG = "Downloads"
    }
}

/** Hilfsfunktion für die UI: Bytes lesbar formatieren. */
fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB")
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return String.format(java.util.Locale.GERMANY, "%.1f %s", value, units[unit])
}
