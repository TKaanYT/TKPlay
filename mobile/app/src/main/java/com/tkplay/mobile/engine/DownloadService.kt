package com.tkplay.mobile.engine

import com.tkplay.mobile.data.tx
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.tkplay.mobile.MainActivity
import com.tkplay.mobile.R
import com.tkplay.mobile.data.DlStatus
import com.tkplay.mobile.data.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

/** Long jobs other than downloads (converting): shown in the same notification so they continue while the app is in the background. */
object Work {
    val label = MutableStateFlow<String?>(null)

    suspend fun <T> run(context: Context, name: String, block: suspend () -> T): T {
        label.value = name
        // Android doesn't start a new service while the app is in the background; the job still continues.
        runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
        try { return block() } finally { label.value = null }
    }
}

/** Shows a notification while downloading; the work doesn't stop when the screen turns off. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, tx("Downloads", "İndirmeler"), NotificationManager.IMPORTANCE_LOW))
        startForeground(ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        scope.launch {
            combine(Store.data.map { it.downloads }.distinctUntilChanged(), Work.label) { d, w -> d to w }.sample(700).collect {
                if (idle()) stopSelf() else manager.notify(ID, build())
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (idle()) stopSelf()
        return START_NOT_STICKY
    }

    private fun idle() = Downloads.active.isEmpty() && Work.label.value == null

    /** When Android 15+'s daily time limit is used up: jobs stop, and the user continues them by opening the app. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Downloads.active.forEach { Downloads.pause(it.id) }
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun build(): Notification {
        val list = Downloads.active
        val running = list.filter { it.status != DlStatus.QUEUED }
        val first = running.firstOrNull() ?: list.firstOrNull()
        val progress = running.map { it.progress }.average().takeIf { !it.isNaN() } ?: 0.0
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(if (list.size > 1) tx("${list.size} downloading", "${list.size} indirme sürüyor") else first?.track?.title ?: Work.label.value ?: tx("Download", "İndirme"))
            .setContentText(if (list.size > 1) first?.track?.title else first?.detail)
            .setProgress(100, (progress * 100).toInt(), progress == 0.0)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 1, Intent(this, MainActivity::class.java).putExtra(MainActivity.OPEN_TAB, "downloads"),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
            .build()
    }

    private companion object {
        const val CHANNEL = "indirme"
        const val ID = 41
    }
}
