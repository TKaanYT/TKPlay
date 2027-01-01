package com.tkplay.mobile

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.session.MediaSessionService
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import com.tkplay.mobile.data.Eq
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Engine
import com.tkplay.mobile.engine.ListenService
import com.tkplay.mobile.engine.Resolved
import com.tkplay.mobile.engine.Stream
import com.tkplay.mobile.player.PlaybackService
import com.tkplay.mobile.player.PlayerState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Assert.assertFalse
import com.tkplay.mobile.player.LastQueue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioTrack
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** The chain screen → controller → service → ExoPlayer with a real HTTP stream (the decoders are fake). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PlaybackTest {
    @get:Rule val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val hits = ConcurrentHashMap<String, Int>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { x ->
            val name = x.requestURI.path.substringAfterLast('/')
            hits.merge(name, 1, Int::plus)
            val body = PlaybackTest::class.java.getResourceAsStream("/$name")?.readBytes()
            if (body == null) { x.sendResponseHeaders(403, -1); x.close(); return@createContext }
            val from = x.requestHeaders.getFirst("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
            if (from > 0) x.responseHeaders["Content-Range"] = "bytes $from-${body.size - 1}/${body.size}"
            x.sendResponseHeaders(if (from > 0) 206 else 200, (body.size - from).toLong())
            runCatching { x.responseBody.use { it.write(body, from, body.size - from) } }
        }
        start()
    }

    private fun url(n: String) = "http://127.0.0.1:${server.address.port}/$n"
    private fun online(n: Int) = Track("web:https://yt/$n", "Parça $n", "Sanatçı", 6, webUrl = "https://yt/$n")

    /** Prepares the address the engine would resolve. */
    @Suppress("UNCHECKED_CAST")
    private fun resolved(t: Track, audio: String?, video: String? = null) {
        val f = Engine::class.java.getDeclaredField("cache").apply { isAccessible = true }
        fun s(n: String) = Stream(url(n), mapOf("User-Agent" to "UA"), n, false)
        (f.get(null) as MutableMap<String, Pair<Long, Resolved>>)[t.webUrl!!] = System.currentTimeMillis() to
            Resolved(t, audio?.let(::s), if (video == null) emptyMap() else mapOf(360 to Resolved.Video(s(video), false)))
    }

    private fun until(what: String, check: () -> Boolean) {
        repeat(1500) {
            if (check()) return
            ShadowSystemClock.advanceBy(Duration.ofMillis(20))
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(4)
        }
        throw AssertionError("$what olmadı: ${PlayerState.now.value.copy(queue = emptyList())} ses=$loud durum=${PlayerState.player?.playbackState} hata=${PlayerState.player?.playerError?.cause}")
    }

    @Before fun start() {
        Store.init(app); Downloads.init(app); PlayerState.init(app); Screen.on.value = true
        ShadowAudioTrack.addAudioDataListener(ear)
        service()
    }

    /** Builds the service like Android does and makes it possible to connect. */
    private fun service() {
        running = Robolectric.buildService(PlaybackService::class.java).create()
        val service = running.get()
        val name = ComponentName(app, PlaybackService::class.java)
        shadowOf(app).setComponentNameAndServiceForBindService(
            name, service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE).setComponent(name)),
        )
    }

    private lateinit var running: ServiceController<PlaybackService>
    @After fun stop() { ShadowAudioTrack.removeAudioDataListener(ear); running.destroy(); shadowOf(Looper.getMainLooper()).idle(); server.stop(0) }

    /** The level of the last 100 ms written to the speaker. */
    private var loud = 0.0
    private val last = ArrayDeque<Double>()
    private val ear = ShadowAudioTrack.OnAudioDataWrittenListener { _, bytes, _ ->
        val s = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).asShortBuffer()
        while (s.hasRemaining()) last.addLast(s.get().toDouble())
        while (last.size > 9600) last.removeFirst()
        if (last.size == 9600) loud = sqrt(last.sumOf { it * it } / 9600)
    }

    @Test fun equalizerReachesTheSpeaker() {
        val wav = File.createTempFile("ton", ".wav"); val frames = 48_000 * 60
        val b = ByteBuffer.allocate(44 + frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + frames * 4).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2)
            .putInt(48_000).putInt(48_000 * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt(frames * 4)
        repeat(frames) { val v = (sin(2 * PI * 1000 * it / 48_000) * 8000).toInt().toShort(); b.putShort(v).putShort(v) }
        wav.writeBytes(b.array())
        val plain = 8000 / sqrt(2.0)
        fun db() = 20 * log10(loud / plain)
        try {
            PlayerState.play(listOf(Track("ton", "Ton", localUri = wav.toURI().toString())), 0)
            // The fake speaker takes sound without waiting; it goes back to the start so the tone doesn't end.
            PlayerState.cycleRepeat()
            until("düz ses") { PlayerState.now.value.playing && abs(db()) < 0.05 }
            Store.settings { it.copy(eq = Eq(on = true, gains = List(10) { i -> if (i == 5) -12f else 0f })) }
            until("1 kHz'in kısılması") { abs(db() + 12) < 0.2 }
            Store.settings { it.copy(eq = it.eq.copy(on = false)) }
            until("kapanınca eski ses") { abs(db()) < 0.05 }
        } finally {
            Store.settings { it.copy(eq = Eq()) }; PlayerState.cycleRepeat(); PlayerState.cycleRepeat(); PlayerState.stop(); wav.delete()
        }
    }

    /** Paused and another app opened: everything closes; coming back, the same song continues from the same place. */
    @Test fun closesItselfWhenIdleAndResumesWhereItStopped() {
        val a = online(1); val b = online(2)
        resolved(a, "ses.m4a"); resolved(b, "ses.m4a")
        PlayerState.play(listOf(a, b), 1)
        // The controller only estimates the position from the (fake) clock; on a busy PC the real player may not have started yet.
        fun played() = (running.get().javaClass.getDeclaredField("session").apply { isAccessible = true }.get(running.get()) as androidx.media3.session.MediaSession).player.currentPosition
        until("çalma") { PlayerState.now.value.playing && played() > 800 }
        fun wait(ms: Long) = repeat((ms / 1000).toInt()) { ShadowSystemClock.advanceBy(Duration.ofSeconds(1)); shadowOf(Looper.getMainLooper()).idle() }
        PlayerState.pause(); until("duraklama") { !PlayerState.now.value.playing }
        wait(300_000)
        val at = PlayerState.positionMs; assertTrue("Konum: $at", at > 0)
        assertFalse("Ekrandayken kapanmamalı", shadowOf(running.get()).isStoppedBySelf)
        Screen.on.value = false
        wait(120_000); assertFalse("Hemen kapanmamalı", shadowOf(running.get()).isStoppedBySelf)
        wait(70_000); assertTrue("Boştayken kapanmalı", shadowOf(running.get()).isStoppedBySelf)
        assertNull(PlayerState.player)

        // Windows doesn't overwrite the old file when renaming (Android does); it is deleted first for the test.
        File(app.filesDir, "sira.json").delete()
        running.destroy(); shadowOf(Looper.getMainLooper()).idle()
        until("kayıt") { LastQueue.load(app)?.let { it.index == 1 && it.positionMs == at } == true }
        service()
        Screen.on.value = true; PlayerState.connect()
        until("aynı şarkı") { PlayerState.player != null && PlayerState.now.value.track?.id == b.id }
        assertEquals(2, PlayerState.now.value.queue.size); assertFalse(PlayerState.now.value.playing)
        assertEquals(at.toDouble(), PlayerState.positionMs.toDouble(), 50.0)
        PlayerState.toggle(); until("devam") { PlayerState.now.value.playing && PlayerState.positionMs > at }
        PlayerState.stop()
    }

    /** A video in another app takes the audio focus; the music only stops for it when the user wants that. Calls and alarms always stop it. */
    @Test fun goesOnWithVideosButStopsForCalls() = mixing()
    /** Android 10 and 11 don't report calls; the app looks itself. */
    @Test @Config(sdk = [29]) fun goesOnWithVideosButStopsForCallsOnAndroid10() = mixing()

    private fun mixing() {
        val audio = app.getSystemService(AudioManager::class.java); val system = shadowOf(audio)
        fun playing() = PlayerState.player?.playWhenReady == true && PlayerState.now.value.playing
        fun sounds(vararg usage: Int) = system.setActivePlaybackConfigurationsFor(usage.map { AudioAttributes.Builder().setUsage(it).build() }, true)
        val a = online(1); resolved(a, "ses.m4a")
        try {
            PlayerState.play(listOf(a), 0); PlayerState.cycleRepeat()
            until("çalma") { playing() }
            assertNull("Ses odağı istenmemeli", system.lastAudioFocusRequest)
            sounds(AudioAttributes.USAGE_MEDIA); repeat(100) { ShadowSystemClock.advanceBy(Duration.ofMillis(20)); shadowOf(Looper.getMainLooper()).idle() }
            until("videoyla birlikte çalma") { playing() }

            audio.mode = AudioManager.MODE_IN_CALL; until("aramada durma") { !playing() }
            audio.mode = AudioManager.MODE_NORMAL; until("aramadan sonra devam") { playing() }
            sounds(AudioAttributes.USAGE_ALARM); until("alarmda durma") { !playing() }
            sounds(); until("alarmdan sonra devam") { playing() }
            sounds(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE); until("yol tarifinde kısılma") { player().volume < 0.5f && playing() }
            sounds(); until("eski ses") { player().volume == 1f }

            // Paused by the user before the call: stays paused after it.
            PlayerState.pause(); until("duraklama") { !playing() }
            audio.mode = AudioManager.MODE_IN_CALL; repeat(150) { ShadowSystemClock.advanceBy(Duration.ofMillis(20)); shadowOf(Looper.getMainLooper()).idle() }
            audio.mode = AudioManager.MODE_NORMAL; repeat(150) { ShadowSystemClock.advanceBy(Duration.ofMillis(20)); shadowOf(Looper.getMainLooper()).idle() }
            assertFalse(playing())
            PlayerState.toggle(); until("sürdürme") { playing() }

            // While Music Finder listens, and when the setting is off, a video stops the music like before.
            ListenService.on.value = true
            until("odak isteği") { system.lastAudioFocusRequest != null && playing() }
            ListenService.on.value = false
            Store.settings { it.copy(mixAudio = false) }
            until("ayar kapalı") { playing() }
            system.lastAudioFocusRequest.let { it.listener ?: it.audioFocusRequest!!.let { r -> r.javaClass.getMethod("getOnAudioFocusChangeListener").invoke(r) as AudioManager.OnAudioFocusChangeListener } }
                .onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            until("videoda durma") { !playing() }
        } finally {
            ListenService.on.value = false; audio.mode = AudioManager.MODE_NORMAL; sounds()
            Store.settings { it.copy(mixAudio = true) }; PlayerState.cycleRepeat(); PlayerState.cycleRepeat(); PlayerState.stop()
        }
    }

    private fun player() = (running.get().javaClass.getDeclaredField("session").apply { isAccessible = true }.get(running.get()) as androidx.media3.session.MediaSession).player

    @Test fun playsOnlineQueueSwitchesToVideoAndReportsErrors() {
        val now = PlayerState.now
        val list = (1..4).map(::online)
        resolved(list[0], "ses.m4a"); resolved(list[1], "ses.m4a", "video.mp4"); resolved(list[2], "ses.m4a")
        resolved(list[3], "yok.m4a")

        PlayerState.play(list, 0)
        until("ilk parça çalma") { now.value.playing && now.value.durationMs in 5900..6100 }
        assertEquals(4, now.value.queue.size)
        assertEquals("Parça 1", now.value.track!!.title)
        assertEquals(list[1], now.value.queue[1])

        PlayerState.next()
        until("ikinci parça") { now.value.playing && now.value.index == 1 }
        PlayerState.switchKind(Kind.VIDEO)
        until("video") { now.value.track?.kind == Kind.VIDEO && now.value.playing && PlayerState.player!!.currentTracks.groups.size == 2 }
        assertTrue(hits["video.mp4"]!! >= 1)
        PlayerState.switchKind(Kind.AUDIO)
        until("sese dönüş") { now.value.track?.kind == Kind.AUDIO && now.value.playing && PlayerState.player!!.currentTracks.groups.size == 1 }

        PlayerState.toggle(); until("duraklatma") { !now.value.playing }
        PlayerState.seekTo(3000); until("ileri sarma") { PlayerState.positionMs in 2900..3300 }
        PlayerState.toggle(); until("sürdürme") { now.value.playing }

        PlayerState.toggleShuffle(); until("karışık") { now.value.shuffle }
        PlayerState.toggleShuffle(); until("karışık kapalı") { !now.value.shuffle }
        PlayerState.cycleRepeat(); until("tekrar") { now.value.repeat == Player.REPEAT_MODE_ALL }
        PlayerState.cycleRepeat(); PlayerState.cycleRepeat(); until("tekrar kapalı") { now.value.repeat == Player.REPEAT_MODE_OFF }

        // Goes to the next track by itself.
        until("sonraki parçaya geçiş") { now.value.index == 2 && now.value.playing }
        // The last track can't be opened: it is tried once more, then gives a clear error.
        PlayerState.jumpTo(3)
        until("hata bildirimi") { now.value.error != null }
        assertTrue(now.value.error!!, now.value.error!!.endsWith("."))
        PlayerState.jumpTo(0)
        until("hatadan sonra çalma") { now.value.playing && now.value.index == 0 && now.value.error == null }
        assertNull(now.value.error)
    }
}
