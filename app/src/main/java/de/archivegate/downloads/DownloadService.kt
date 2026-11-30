package de.archivegate.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dagger.hilt.android.AndroidEntryPoint
import de.archivegate.MainActivity
import de.archivegate.R
import de.archivegate.data.db.DownloadEntity
import de.archivegate.data.db.DownloadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Hält den Prozess während laufender Downloads im Vordergrund und zeigt den Fortschritt.
 * Beendet sich selbst, sobald nichts mehr läuft.
 */
@AndroidEntryPoint
class DownloadService : Service() {

    @Inject lateinit var downloads: DownloadController

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, buildNotification(emptyList()),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (!observing) {
            observing = true
            scope.launch {
                downloads.downloads.collectLatest { all ->
                    val active = all.filter { it.state == DownloadState.RUNNING || it.state == DownloadState.AWAITING_LOCATION }
                    if (active.isEmpty() && !downloads.hasActiveDownloads) {
                        ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(active))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+: dataSync ist auf 6 h/Tag begrenzt – sauber beenden statt abstürzen.
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun buildNotification(active: List<DownloadEntity>): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_DESTINATION, "downloads"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)

        val single = active.singleOrNull()
        return if (single != null) {
            val total = single.totalBytes
            builder.setContentTitle(single.fileName)
                .setContentText(
                    if (total != null) "${formatBytes(single.downloadedBytes)} / ${formatBytes(total)}"
                    else formatBytes(single.downloadedBytes),
                )
                .setProgress(100, total?.let { (single.downloadedBytes * 100 / it).toInt() } ?: 0, total == null)
                .build()
        } else {
            builder.setContentTitle(getString(R.string.downloads_notification_title, active.size.coerceAtLeast(1)))
                .setProgress(0, 0, true)
                .build()
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.downloads_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    companion object {
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 42
    }
}
