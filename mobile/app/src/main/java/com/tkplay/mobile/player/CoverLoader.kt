package com.tkplay.mobile.player

import com.tkplay.mobile.data.tx
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.common.util.concurrent.ListenableFuture
import com.tkplay.mobile.engine.YouTube
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.guava.future

/** The lock screen cover: the large picture if there is one, otherwise the small one; always square. */
@UnstableApi
class CoverLoader(private val context: Context) : BitmapLoader {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun supportsMimeType(mimeType: String) = mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        scope.future { square(BitmapFactory.decodeByteArray(data, 0, data.size) ?: error(tx("Couldn't read the cover", "Kapak okunamadı"))) }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = scope.future {
        val small = uri.toString()
        listOf(YouTube.bigThumb(small), small).distinct().firstNotNullOfOrNull { url ->
            SingletonImageLoader.get(context).execute(ImageRequest.Builder(context).data(url).allowHardware(false).build()).image?.toBitmap()
        }?.let(::square) ?: error(tx("Couldn't download the cover", "Kapak indirilemedi"))
    }

    private fun square(b: Bitmap): Bitmap {
        val side = minOf(b.width, b.height)
        return Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side)
    }
}
