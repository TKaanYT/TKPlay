package com.tkplay.mobile.player

import com.tkplay.mobile.data.tx
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.json
import com.tkplay.mobile.engine.Downloads
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class NowPlaying(
    val track: Track? = null,
    val playing: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val speed: Float = 1f,
    val durationMs: Long = 0,
    val queue: List<Track> = emptyList(),
    val index: Int = 0,
)

/** The only place where the screens talk to the playback service. */
object PlayerState : Player.Listener {
    private const val TRACK = "track"
    private val state = MutableStateFlow(NowPlaying())
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e ->
            Log.e("TKPlay", tx("Player error", "Çalar hatası"), e)
            state.value = state.value.copy(loading = false, error = tx("Couldn't start the player. Open the app again.", "Çalar başlatılamadı. Uygulamayı yeniden aç."))
        },
    )
    private val connecting = Mutex()
    private lateinit var app: Context
    private var controller: MediaController? = null
    val now: StateFlow<NowPlaying> = state

    val player: Player? get() = controller
    val positionMs: Long get() = controller?.currentPosition ?: 0

    fun init(context: Context) { app = context.applicationContext }

    /** Connects to the service if it is already playing, otherwise starts it. */
    fun connect() { scope.launch { get() } }

    private suspend fun get(): MediaController = connecting.withLock {
        controller?.takeIf { it.isConnected } ?: MediaController.Builder(
            app, SessionToken(app, ComponentName(app, PlaybackService::class.java)),
        ).buildAsync().await().also {
            controller = it
            it.addListener(this)
            refreshQueue(it)
            refresh(it)
        }
    }

    /** Released when the playback service closes; when a screen opens, [connect] starts a new one. */
    fun disconnect() {
        controller?.run { removeListener(this@PlayerState); release() }
        controller = null
    }

    private fun with(block: (MediaController) -> Unit) { scope.launch { block(get()) } }

    fun play(tracks: List<Track>, index: Int, shuffle: Boolean? = null) {
        if (tracks.isEmpty()) return
        val at = index.coerceIn(tracks.indices)
        state.value = state.value.copy(track = tracks[at], loading = true, error = null)
        with { c ->
            shuffle?.let { c.shuffleModeEnabled = it }
            c.setMediaItems(tracks.map(::item), at, 0)
            c.prepare()
            c.play()
        }
    }

    fun playNext(t: Track) = with { c ->
        if (c.mediaItemCount == 0) return@with play(listOf(t), 0)
        c.addMediaItem(c.currentMediaItemIndex + 1, item(t))
        Downloads.messages.tryEmit(tx("Next: ${t.title}", "Sıradaki: ${t.title}"))
    }

    fun enqueue(t: List<Track>) = with { c ->
        if (c.mediaItemCount == 0) return@with play(t, 0)
        c.addMediaItems(t.map(::item))
        Downloads.messages.tryEmit(tx("Added to the queue", "Sıraya eklendi"))
    }

    fun toggle() = with { c ->
        when {
            c.isPlaying -> c.pause()
            else -> {
                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition(0)
                c.play()
            }
        }
    }

    fun pause() = with { it.pause() }
    fun next() = with { it.seekToNextMediaItem(); recover(it) }
    fun previous() = with { it.seekToPrevious(); recover(it) }
    fun seekTo(ms: Long) = with { it.seekTo(ms) }
    fun jumpTo(index: Int) = with { it.seekToDefaultPosition(index); recover(it); it.play() }
    fun removeAt(index: Int) = with { it.removeMediaItem(index) }
    fun setSpeed(v: Float) = with { it.setPlaybackSpeed(v) }
    fun toggleShuffle() = with { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    fun cycleRepeat() = with {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }
    fun stop() = with { it.stop(); it.clearMediaItems() }

    /** Opens the playing online track as sound or video from the same position. */
    fun switchKind(kind: Kind, height: Int = Store.now.settings.streamHeight) = with { c ->
        val t = state.value.track?.takeIf { it.webUrl != null } ?: return@with
        val at = c.currentPosition
        val web = t.online(kind)
        c.replaceMediaItem(c.currentMediaItemIndex, item(web, height, keepOnline = true))
        c.seekTo(c.currentMediaItemIndex, at)
        c.prepare()
        c.play()
    }

    private fun recover(c: MediaController) { if (c.playbackState == Player.STATE_IDLE) c.prepare() }

    internal fun item(track: Track) = item(track, Store.now.settings.streamHeight)

    private fun item(track: Track, height: Int, keepOnline: Boolean = false): MediaItem {
        val t = if (keepOnline) track else Store.preferLocal(track)
        val uri = t.localUri?.toUri() ?: PlaybackService.streamUri(t.webUrl!!, t.kind == Kind.VIDEO, height, t.referer)
        return MediaItem.Builder()
            .setMediaId(t.id)
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist.ifEmpty { "TKPlay" })
                    .setArtworkUri(t.thumb?.toUri())
                    .setMediaType(if (t.kind == Kind.VIDEO) MediaMetadata.MEDIA_TYPE_VIDEO else MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setExtras(Bundle().apply { putString(TRACK, json.encodeToString(Track.serializer(), t)) })
                    .build()
            ).build()
    }

    internal fun trackOf(m: MediaItem?): Track? =
        m?.mediaMetadata?.extras?.getString(TRACK)?.let { runCatching { json.decodeFromString(Track.serializer(), it) }.getOrNull() }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.contains(Player.EVENT_TIMELINE_CHANGED)) refreshQueue(player)
        refresh(player)
    }

    private fun refreshQueue(p: Player) {
        state.value = state.value.copy(queue = (0 until p.mediaItemCount).mapNotNull { trackOf(p.getMediaItemAt(it)) })
    }

    private var counted: MediaItem? = null

    private fun refresh(p: Player) {
        val t = trackOf(p.currentMediaItem)
        // Only a track that really started playing counts.
        if (p.isPlaying && t != null && p.currentMediaItem !== counted) { counted = p.currentMediaItem; Store.countPlay(t) }
        state.value = state.value.copy(
            track = t,
            playing = p.isPlaying,
            loading = p.playWhenReady && p.playbackState == Player.STATE_BUFFERING,
            error = p.playerError?.let(::describe),
            shuffle = p.shuffleModeEnabled,
            repeat = p.repeatMode,
            speed = p.playbackParameters.speed,
            durationMs = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: ((t?.seconds ?: 0) * 1000),
            index = p.currentMediaItemIndex,
        )
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun describe(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> tx("The file wasn't found. It may have been deleted or moved.", "Dosya bulunamadı. Silinmiş ya da taşınmış olabilir.")
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> tx("No internet. Check your connection.", "İnternete ulaşılamadı. Bağlantını kontrol et.")
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> tx("The phone can't play this file format.", "Bu dosya biçimini telefon çalamıyor.")
        else -> e.cause?.message?.takeIf { it.startsWith(LazySource.MESSAGE) }?.removePrefix(LazySource.MESSAGE)
            ?: tx("Couldn't open the track. Try again or choose another result.", "Parça açılamadı. Yeniden dene ya da başka bir sonucu seç.")
    }
}
