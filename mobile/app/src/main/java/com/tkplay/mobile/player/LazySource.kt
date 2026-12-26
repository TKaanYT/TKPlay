package com.tkplay.mobile.player

import com.tkplay.mobile.data.tx
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.Allocator
import com.tkplay.mobile.engine.friendly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * An online track's real address is resolved only when its turn comes (addresses are short-lived).
 * ExoPlayer prepares the next track in advance, so there is no wait in between.
 */
@UnstableApi
class LazySource(
    private val item: MediaItem,
    private val build: suspend () -> MediaSource,
) : CompositeMediaSource<Unit>() {
    private var scope: CoroutineScope? = null
    private var child: MediaSource? = null
    private var error: IOException? = null

    companion object {
        /** Marks error texts that may be shown to the user. */
        const val MESSAGE = "TKPlay: "
    }

    override fun getMediaItem() = item

    override fun prepareSourceInternal(listener: TransferListener?) {
        super.prepareSourceInternal(listener)
        error = null
        val s = CoroutineScope(Handler(Looper.myLooper()!!).asCoroutineDispatcher()).also { scope = it }
        s.launch {
            try {
                val source = build()
                child = source
                prepareChildSource(Unit, source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = IOException(MESSAGE + friendly(e, tx("Couldn't open the track. Try again or choose another result.", "Parça açılamadı. Yeniden dene ya da başka bir sonucu seç.")), e)
            }
        }
    }

    override fun maybeThrowSourceInfoRefreshError() {
        error?.let { throw it }
        super.maybeThrowSourceInfoRefreshError()
    }

    override fun onChildSourceInfoRefreshed(id: Unit, source: MediaSource, timeline: Timeline) = refreshSourceInfo(timeline)

    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startUs: Long): MediaPeriod =
        child!!.createPeriod(id, allocator, startUs)

    override fun releasePeriod(period: MediaPeriod) { child?.releasePeriod(period) }

    override fun releaseSourceInternal() {
        scope?.cancel()
        scope = null
        super.releaseSourceInternal()
        child = null
    }
}
