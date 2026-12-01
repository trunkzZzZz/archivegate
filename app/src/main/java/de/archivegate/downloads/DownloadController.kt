package de.archivegate.downloads

import android.content.Context
import android.content.ClipData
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Nimmt Downloads von GeckoView entgegen (ContentDelegate.onExternalResponse) und schreibt
 * sie per Storage Access Framework in den vom Nutzer gewählten Ordner.
 *
 * Wichtig: Gecko verwirft den Antwort-Stream, wenn er eine Weile nicht gelesen wird
 * (auf dem Gerät beobachtet: ~30 s Ordnerauswahl -> "IOException: Unknown error").
 * Deshalb wird JEDER Download sofort gelesen – direkt in den Zielordner, oder, solange
 * noch kein Ordner gewählt ist, in eine Cache-Datei, die danach verschoben wird.
 *
 * Ein Vordergrund-Service hält den Prozess am Leben. Nach einem Prozess-Tod werden
 * laufende Einträge als "unterbrochen" markiert – fortsetzen kann man sie nicht.
 */
@Singleton
class DownloadController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: DownloadDao,
    private val settings: SettingsRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val jobs = ConcurrentHashMap<String, Job>()
    private val bodies = ConcurrentHashMap<String, InputStream>()
    /** Vollständig in den Cache geladene Downloads, die noch auf einen Ordner warten. */
    private val spooled = ConcurrentHashMap<String, File>()
    private val spoolDir = File(context.cacheDir, "downloads")

    /** Download wartet auf die Ordnerauswahl – die UI zeigt daraufhin den SAF-Picker. */
    private val _locationRequest = MutableStateFlow<String?>(null)
    val locationRequest: StateFlow<String?> = _locationRequest.asStateFlow()

    val downloads: Flow<List<DownloadEntity>> = dao.observeAll()

    val hasActiveDownloads: Boolean get() = jobs.isNotEmpty() || spooled.isNotEmpty()

    init {
        scope.launch(Dispatchers.IO) {
            dao.failInterrupted("unterbrochen (App wurde beendet)")
            spoolDir.deleteRecursively() // Reste eines abgebrochenen Laufs
        }
    }

    /** Aufruf aus GeckoView (Main-Thread). */
    fun onExternalResponse(response: WebResponse) {
        val body = response.body
        if (body == null) {
            Log.w(TAG, "Download ohne Body: ${response.uri}")
            return
        }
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
            state = DownloadState.RUNNING,
            error = null,
            createdAt = System.currentTimeMillis(),
            finishedAt = null,
        )
        bodies[entity.id] = body
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
        jobs[entity.id] = scope.launch(Dispatchers.IO) { run(entity, body) }
    }

    /** Ergebnis des SAF-Pickers. `null` = abgebrochen -> wartende Downloads verwerfen. */
    fun onLocationChosen(tree: Uri?) {
        _locationRequest.value = null
        scope.launch(Dispatchers.IO) {
            if (tree == null) {
                dao.observeAll().first()
                    .filter { it.state == DownloadState.AWAITING_LOCATION || (it.state == DownloadState.RUNNING && it.documentUri == null) }
                    .forEach { cancel(it.id) }
                return@launch
            }
            persist(tree)
            // Fertig gepufferte Downloads jetzt verschieben; laufende tun das selbst bei Abschluss.
            spooled.keys.toList().forEach { id -> finalizeSpooled(id, tree) }
        }
    }

    /** Neuer Standardordner (über "Ordner ändern"). */
    suspend fun changeFolder(tree: Uri) = persist(tree)

    fun cancel(id: String) {
        jobs.remove(id)?.cancel()
        bodies.remove(id)?.let { runCatching { it.close() } }
        spooled.remove(id)?.delete()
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

    /**
     * Teilen der Datei selbst (nicht des Links). Die Ziel-App erhält nur für diese eine Datei
     * Lesezugriff – über ClipData, damit die Berechtigung auch durch den Auswahldialog greift.
     */
    fun shareIntent(d: DownloadEntity): Intent? {
        val uri = d.documentUri?.let(Uri::parse) ?: return null
        val send = Intent(Intent.ACTION_SEND)
            .setType(d.mimeType.ifBlank { "application/octet-stream" })
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TITLE, d.fileName)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(d.fileName, uri)
        return Intent.createChooser(send, null)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    // ---------------------------------------------------------------------------------------

    private suspend fun run(initial: DownloadEntity, body: InputStream) {
        val id = initial.id
        var target: Uri? = null
        var spoolFile: File? = null
        try {
            dao.upsert(initial)
            val tree = currentTree()
            if (tree != null) {
                // Ordner bekannt: direkt dorthin streamen.
                val doc = createDocument(tree, initial)
                target = doc.uri
                dao.upsert(initial.copy(documentUri = doc.uri.toString(), fileName = doc.name ?: initial.fileName))
                val written = openDocument(doc.uri).use { out -> copy(body, out, id) }
                complete(id, written)
            } else {
                // Noch kein Ordner: sofort in den Cache lesen und parallel nach dem Ordner fragen.
                _locationRequest.value = id
                spoolDir.mkdirs()
                spoolFile = File(spoolDir, "$id.part")
                spoolFile.outputStream().use { out -> copy(body, out, id) }
                spooled[id] = spoolFile
                val chosen = currentTree()
                if (chosen != null) finalizeSpooled(id, chosen)
                else dao.get(id)?.let { dao.upsert(it.copy(state = DownloadState.AWAITING_LOCATION)) }
            }
        } catch (e: CancellationException) {
            target?.let(::deleteDocument)
            spoolFile?.delete()
            throw e
        } catch (e: Exception) {
            target?.let(::deleteDocument)
            spoolFile?.delete()
            spooled.remove(id)
            // Abbruch durch den Nutzer schließt den Stream -> IOException statt CancellationException.
            if (!currentCoroutineContext().isActive) return
            Log.w(TAG, "Download fehlgeschlagen: ${initial.url}", e)
            fail(id, e)
        } finally {
            bodies.remove(id)
            jobs.remove(id)
        }
    }

    private suspend fun finalizeSpooled(id: String, tree: Uri) {
        val file = spooled.remove(id) ?: return
        var target: Uri? = null
        try {
            val entity = dao.get(id) ?: return
            val doc = createDocument(tree, entity)
            target = doc.uri
            dao.upsert(entity.copy(state = DownloadState.RUNNING, documentUri = doc.uri.toString(), fileName = doc.name ?: entity.fileName))
            val written = openDocument(doc.uri).use { out -> file.inputStream().use { input -> copy(input, out, id) } }
            complete(id, written)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            target?.let(::deleteDocument)
            Log.w(TAG, "Verschieben in den Download-Ordner fehlgeschlagen", e)
            fail(id, e)
        } finally {
            file.delete()
        }
    }

    private suspend fun copy(input: InputStream, out: OutputStream, id: String): Long {
        val buffer = ByteArray(64 * 1024)
        var written = 0L
        var lastReport = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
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
        return written
    }

    private suspend fun complete(id: String, written: Long) {
        val done = dao.get(id) ?: return
        dao.upsert(
            done.copy(
                state = DownloadState.COMPLETED, downloadedBytes = written,
                totalBytes = done.totalBytes ?: written, finishedAt = System.currentTimeMillis(),
            ),
        )
    }

    private suspend fun fail(id: String, e: Exception) {
        dao.get(id)?.let {
            dao.upsert(it.copy(state = DownloadState.FAILED, error = e.message ?: e::class.simpleName, finishedAt = System.currentTimeMillis()))
        }
    }

    private suspend fun currentTree(): Uri? =
        settings.settings.first().downloadTreeUri?.let(Uri::parse)?.takeIf(::hasPermission)

    private suspend fun persist(tree: Uri) {
        context.contentResolver.takePersistableUriPermission(
            tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        settings.setDownloadTreeUri(tree.toString())
    }

    private fun hasPermission(tree: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }

    private fun createDocument(tree: Uri, entity: DownloadEntity): DocumentFile {
        val dir = DocumentFile.fromTreeUri(context, tree) ?: error("Ordner nicht verfügbar")
        return dir.createFile(entity.mimeType, entity.fileName) ?: error("Datei konnte nicht angelegt werden")
    }

    private fun openDocument(uri: Uri): OutputStream =
        requireNotNull(context.contentResolver.openOutputStream(uri, "w")) { "Ausgabestrom nicht verfügbar" }

    private fun deleteDocument(uri: Uri) {
        runCatching { DocumentFile.fromSingleUri(context, uri)?.delete() }
    }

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
