package com.tkplay.mobile.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Music that plays together with other apps doesn't ask Android for the sound, so Android doesn't stop it for a call either.
 * This does it instead: it pauses for calls, ringtones and alarms, and gets quieter while navigation or the assistant speaks.
 */
internal class Calls(private val context: Context, private val player: Player) {
    private val audio = context.getSystemService(AudioManager::class.java)
    /** Paused by a call; continues when it ends. */
    val held = MutableStateFlow(false)
    private var heldAt = 0L
    private var calling = false

    /** Works until it is cancelled. */
    suspend fun watch() {
        val sounds = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) = check()
        }
        // Someone who presses play during a call decides for themselves from then on.
        val user = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { if (playWhenReady) held.value = false }
        }
        audio.registerAudioPlaybackCallback(sounds, Handler(Looper.getMainLooper()))
        player.addListener(user)
        try {
            check()
            if (Build.VERSION.SDK_INT >= 31) {
                val mode = AudioManager.OnModeChangedListener { check() }
                audio.addOnModeChangedListener(context.mainExecutor, mode)
                try { awaitCancellation() } finally { audio.removeOnModeChangedListener(mode) }
            }
            // Android 10 and 11 don't report the start and end of a call.
            while (true) { delay(1_000); if (player.playWhenReady || held.value) check() }
        } finally {
            audio.unregisterAudioPlaybackCallback(sounds)
            player.removeListener(user)
            player.volume = 1f
            held.value = false
            calling = false
        }
    }

    private fun check() {
        val usages = audio.activePlaybackConfigurations.map { it.audioAttributes.usage }
        player.volume = if (usages.any { it in SPEAKING }) 0.2f else 1f
        val now = audio.mode != AudioManager.MODE_NORMAL || usages.any { it in RINGING }
        if (now == calling) return
        calling = now
        if (now) {
            if (!player.playWhenReady) return
            player.pause()
            held.value = true
            heldAt = SystemClock.elapsedRealtime()
        } else if (held.value) {
            held.value = false
            if (SystemClock.elapsedRealtime() - heldAt < RESUME_MS) player.play()
        }
    }

    private companion object {
        val RINGING = setOf(AudioAttributes.USAGE_NOTIFICATION_RINGTONE, AudioAttributes.USAGE_ALARM)
        val SPEAKING = setOf(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE, AudioAttributes.USAGE_ASSISTANT)
        /** Ten minutes after a pause the service may no longer start playing in the background. */
        const val RESUME_MS = 9 * 60_000L
    }
}
