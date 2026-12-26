package com.tkplay.mobile.engine

import com.tkplay.mobile.data.tx
import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Reads the microphone, or (with [projection]) the sound playing on the phone, as mono 16 bit. */
object Recorder {
    const val RATE = 44_100

    /** 0–1, for the level meter on the screen. */
    val level = MutableStateFlow(0f)

    /** Gives pieces to [onChunk] until it is cancelled. The microphone permission must already be granted. */
    @SuppressLint("MissingPermission")
    suspend fun listen(rate: Int = RATE, projection: MediaProjection? = null, onChunk: (ShortArray, Int) -> Unit) = withContext(Dispatchers.IO) {
        val format = AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val size = maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), rate / 5 * 2) * 2
        val record = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(size).apply {
            if (projection == null) setAudioSource(MediaRecorder.AudioSource.MIC)
            else setAudioPlaybackCaptureConfig(
                AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            )
        }.build()
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED) { tx("Couldn't open the microphone. Another app may be using it.", "Mikrofon açılamadı. Başka bir uygulama kullanıyor olabilir.") }
            record.startRecording()
            val chunk = ShortArray(rate / 20)
            while (currentCoroutineContext().isActive) {
                val n = record.read(chunk, 0, chunk.size)
                check(n >= 0) { tx("The recording was cut off.", "Ses kaydı kesildi.") }
                var peak = 0
                for (i in 0 until n) peak = maxOf(peak, abs(chunk[i].toInt()))
                level.value = peak / 32768f
                onChunk(chunk, n)
            }
        } finally {
            level.value = 0f
            runCatching { record.stop() }
            record.release()
        }
    }
}
