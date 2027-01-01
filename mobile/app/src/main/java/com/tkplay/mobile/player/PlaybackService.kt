package com.tkplay.mobile.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.tkplay.mobile.MainActivity
import com.tkplay.mobile.R
import com.tkplay.mobile.Screen
import com.tkplay.mobile.browser.Browser
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.engine.Engine
import com.tkplay.mobile.engine.ListenService
import com.tkplay.mobile.engine.Stream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The playback service: works with the screen off, on the lock screen and with headphone buttons. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private lateinit var cache: SimpleCache
    private val scope = MainScope()
    /** Playing, or loading to play. */
    private val busy = MutableStateFlow(false)

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_note) })
        cache = SimpleCache(File(cacheDir, "akis"), LeastRecentlyUsedCacheEvictor(400L * 1024 * 1024), StandaloneDatabaseProvider(this))
        val sound = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        val equalizer = Equalizer()
        scope.launch { Store.data.map { it.settings.eq }.distinctUntilChanged().collect(equalizer::set) }
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean) =
                DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(equalizer))
                    .setEnableFloatOutput(enableFloatOutput).setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams).build()
        }
        val player = ExoPlayer.Builder(this, renderers, Sources())
            .setAudioAttributes(sound, /* handleAudioFocus = */ !Store.now.settings.mixAudio)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // The processor wakes when the sound buffer runs low instead of every 10 ms.
            .experimentalSetDynamicSchedulingEnabled(true)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(30_000, 90_000, 1_000, 2_500).build())
            .build()
        LastQueue.load(this)?.let { q ->
            player.setMediaItems(q.tracks.map(PlayerState::item), q.index.coerceIn(q.tracks.indices), q.positionMs)
            player.shuffleModeEnabled = q.shuffle
            player.repeatMode = q.repeat
        }
        player.addListener(Recover(player))
        // Without the audio focus a video in another app doesn't stop the music. While Music Finder listens to the phone it does, so only the video is heard.
        val calls = Calls(this, player)
        scope.launch {
            combine(Store.data.map { it.settings.mixAudio }, ListenService.on) { mix, listening -> mix && !listening }.distinctUntilChanged().collectLatest { mix ->
                player.setAudioAttributes(sound, !mix)
                if (mix) calls.watch()
            }
        }
        player.addListener(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                val was = busy.value
                busy.value = p.playWhenReady && (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_BUFFERING)
                if (was && !busy.value || events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED)) remember(p)
            }
        })
        // While off the screen the video is neither decoded nor downloaded; only its sound continues.
        scope.launch { Screen.on.collect { on -> player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !on).build() } }
        // When nothing is playing and the app isn't on the screen, it closes shortly after: notification, decoder, web pages, everything.
        scope.launch {
            combine(Screen.on, busy, calls.held) { on, b, held -> on || b || held }.collectLatest { needed ->
                if (needed) return@collectLatest
                // With an open page or a paused song it waits a little: someone who looks up a code in a message should find their place again.
                delay(if (player.playbackState == Player.STATE_IDLE && !Browser.awake) IDLE_EMPTY_MS else IDLE_PAUSED_MS)
                Browser.sleep()
                PlayerState.disconnect()
                pauseAllPlayersAndStopSelf()
            }
        }
        session = MediaSession.Builder(this, player)
            .setBitmapLoader(CacheBitmapLoader(CoverLoader(this)))
            .setCallback(object : MediaSession.Callback {
                // Nobody but the system (lock screen, headphones, car) and the app itself can control the player.
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                    if (controller.isTrusted || controller.packageName == packageName) super.onConnect(session, controller)
                    else MediaSession.ConnectionResult.reject()

                // A track from the controller carries no address; it is rebuilt from the request's information.
                override fun onAddMediaItems(
                    mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>,
                ): ListenableFuture<List<MediaItem>> =
                    Futures.immediateFuture(mediaItems.map { it.buildUpon().setUri(it.requestMetadata.mediaUri).build() })
            })
            .setSessionActivity(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java).putExtra(MainActivity.OPEN_PLAYER, true),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    /** The position is written to disk; writing doesn't hold up the screen. */
    private fun remember(p: Player) {
        val q = LastQueue((0 until p.mediaItemCount).mapNotNull { PlayerState.trackOf(p.getMediaItemAt(it)) }, p.currentMediaItemIndex, p.currentPosition, p.shuffleModeEnabled, p.repeatMode)
        CoroutineScope(disk).launch { LastQueue.save(applicationContext, q) }
    }

    override fun onDestroy() {
        scope.cancel()
        session?.run { remember(player); player.release(); release() }
        session = null
        cache.release()
        super.onDestroy()
    }

    /** An expired address is resolved once more. If that fails too, the next track plays. */
    private class Recover(private val player: ExoPlayer) : Player.Listener {
        private var retried: String? = null
        private var skipped = 0

        override fun onPlayerError(error: PlaybackException) {
            val item = player.currentMediaItem ?: return
            val web = item.requestMetadata.mediaUri?.takeIf { it.scheme == SCHEME }?.getQueryParameter("u")
            if (web != null && retried != item.mediaId) {
                retried = item.mediaId
                Engine.forget(web)
                player.prepare()
            } else if (player.hasNextMediaItem() && player.playWhenReady && skipped < 3) {
                skipped++
                player.seekToNextMediaItem()
                player.prepare()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) { retried = null; skipped = 0 }
        }
    }

    private inner class Sources : MediaSource.Factory {
        private val files = DefaultMediaSourceFactory(this@PlaybackService)

        override fun createMediaSource(item: MediaItem): MediaSource {
            val uri = item.localConfiguration!!.uri
            if (uri.scheme != SCHEME) return files.createMediaSource(item)
            val url = uri.getQueryParameter("u")!!
            val video = uri.getQueryParameter("v") == "1"
            return LazySource(item) {
                val r = Engine.resolve(url, uri.getQueryParameter("r"))
                val picked = if (video) pick(r.videos, uri.getQueryParameter("h")?.toIntOrNull() ?: Store.now.settings.streamHeight) else null
                when {
                    picked == null -> source(r.audio ?: r.videos.values.first().stream, url, item)
                    picked.muxed || r.audio == null -> source(picked.stream, url, item)
                    else -> MergingMediaSource(true, true, source(picked.stream, url, item), source(r.audio, url, item))
                }
            }
        }

        private fun source(s: Stream, page: String, item: MediaItem): MediaSource {
            val web = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
                .setUserAgent(s.headers["User-Agent"]).setDefaultRequestProperties(s.headers)
            val media = item.buildUpon().setUri(s.url).setCustomCacheKey("$page|${s.formatId}").build()
            if (s.hls) return HlsMediaSource.Factory(web).createMediaSource(media)
            val cached: DataSource.Factory = CacheDataSource.Factory().setCache(cache)
                .setUpstreamDataSourceFactory(DefaultDataSource.Factory(this@PlaybackService, web))
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            return ProgressiveMediaSource.Factory(cached).createMediaSource(media)
        }

        override fun setDrmSessionManagerProvider(p: DrmSessionManagerProvider) = this
        override fun setLoadErrorHandlingPolicy(p: LoadErrorHandlingPolicy) = this
        override fun getSupportedTypes() = files.supportedTypes
    }

    companion object {
        const val SCHEME = "tkplay"
        private const val IDLE_EMPTY_MS = 5_000L
        private const val IDLE_PAUSED_MS = 3 * 60_000L
        /** Writes run in order: an old state can't overwrite a newer one. */
        private val disk = Dispatchers.IO.limitedParallelism(1)

        fun <T> pick(videos: Map<Int, T>, wanted: Int): T? =
            (videos.keys.filter { it <= wanted }.maxOrNull() ?: videos.keys.minOrNull())?.let(videos::get)

        fun streamUri(webUrl: String, video: Boolean, height: Int, referer: String? = null): Uri =
            "$SCHEME://akis?u=${Uri.encode(webUrl)}&v=${if (video) 1 else 0}&h=$height${referer?.let { "&r=" + Uri.encode(it) }.orEmpty()}".toUri()
    }
}
