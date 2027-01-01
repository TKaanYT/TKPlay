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
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.tkplay.mobile.MainActivity
import com.tkplay.mobile.R
import com.tkplay.mobile.data.Recognized
import com.tkplay.mobile.ui.RecognizeUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Listens to the playing sound and recognizes it: once sound is heard it asks at seconds 6, 12 and (phone sound) 24. */
suspend fun identify(projection: MediaProjection? = null): Recognized? = coroutineScope {
    val rate = Recorder.RATE
    val steps = if (projection == null) listOf(6, 12) else listOf(6, 12, 24)
    val heard = ShortArray(rate * steps.last())
    val size = MutableStateFlow(0)
    val record = launch {
        Recorder.listen(rate, projection) { x, n ->
            val at = size.value
            // Silence at the start doesn't count: it waits until the user starts the video.
            if (at > 0 || (0 until n).any { x[it] > 60 || x[it] < -60 }) {
                val m = minOf(n, heard.size - at)
                x.copyInto(heard, at, 0, m); size.value = at + m
            }
        }
    }
    try {
        withTimeoutOrNull(if (projection == null) 20_000L else 90_000L) { size.first { it >= rate * steps[0] } }
            ?: error(if (projection == null) tx("The microphone heard nothing. Hold the phone closer to the sound and try again.", "Mikrofona ses gelmedi. Telefonu sese yaklaştırıp tekrar dene.") else tx("No sound was heard on the phone. Some apps (like Spotify) don't allow listening to their sound; use the microphone for them.", "Telefonda ses duyulmadı. Bazı uygulamalar (Spotify gibi) seslerinin dinlenmesine izin vermez; onlar için mikrofonu kullan."))
        steps.firstNotNullOfOrNull { s -> size.first { it >= rate * s }; Shazam.recognize(heard.copyOf(rate * s), rate) }
    } finally {
        record.cancel()
    }
}

/** Listens to the sound playing on the phone. Android wants screen sharing permission and a permanent notification for it; no picture is taken. */
class ListenService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var work: Job? = null
    private var projection: MediaProjection? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, tx("Music Finder", "Müzik Bul"), NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null) })
        startForeground(ID, note(tx("Listening", "Dinleniyor"), tx("Play the music; the result shows here", "Müziği aç; bulununca burada yazar")), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val permit = intent?.let { IntentCompat.getParcelableExtra(it, PERMIT, Intent::class.java) }
        if (work != null || permit == null) { if (work == null) stopSelf(); return START_NOT_STICKY }
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(android.app.Activity.RESULT_OK, permit) ?: run { RecognizeUi.stopped(); stopSelf(); return START_NOT_STICKY }
        projection = p
        p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { work?.cancel() } }, Handler(Looper.getMainLooper()))
        on.value = true
        work = scope.launch {
            val result = try { Result.success(identify(p)) } catch (e: CancellationException) { RecognizeUi.stopped(); stopSelf(); throw e } catch (e: Exception) { Result.failure(e) }
            RecognizeUi.finish(result)
            val found = result.getOrNull()
            manager.notify(ID + 1, if (found != null) note(tx("Found: ${found.title}", "Bulundu: ${found.title}"), found.artist) else note(tx("Not found", "Bulunamadı"), result.exceptionOrNull()?.let { friendly(it, tx("Shazam didn't recognize this sound", "Shazam bu sesi tanımadı")) } ?: tx("Shazam didn't recognize this sound", "Shazam bu sesi tanımadı")))
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        on.value = false
        projection?.stop()
        super.onDestroy()
    }

    private fun note(title: String, text: String): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_note).setContentTitle(title).setContentText(text).setAutoCancel(true)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 2, Intent(this, MainActivity::class.java).putExtra(MainActivity.OPEN_TAB, "recognize"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        ).build()

    companion object {
        private const val CHANNEL = "dinleme"
        private const val ID = 51
        private const val PERMIT = "permit"
        /** Listening to the phone right now. */
        val on = MutableStateFlow(false)

        fun start(context: Context, permit: Intent) = ContextCompat.startForegroundService(context, Intent(context, ListenService::class.java).putExtra(PERMIT, permit))
        fun stop(context: Context) { context.stopService(Intent(context, ListenService::class.java)) }
    }
}
