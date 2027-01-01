package com.tkplay.mobile

import android.app.Application
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.tkplay.mobile.data.Media
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.engine.Covers
import com.tkplay.mobile.engine.Downloads
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

/** Downloading only the cover. The one that uses the internet needs -Dtkplay.live=1 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CoversTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private fun video(id: String, thumb: String? = null) = Track("web:$id", "A/B: $id", webUrl = "https://www.youtube.com/watch?v=$id", thumb = thumb)

    /** A gallery that remembers what was written. */
    class Gallery : android.content.ContentProvider() {
        override fun onCreate() = true
        override fun insert(uri: android.net.Uri, v: android.content.ContentValues?): android.net.Uri { rows += v!!; return android.net.Uri.withAppendedPath(uri, "${rows.size}") }
        override fun update(uri: android.net.Uri, v: android.content.ContentValues?, s: String?, a: Array<String>?): Int { rows[uri.lastPathSegment!!.toInt() - 1].putAll(v); return 1 }
        override fun delete(uri: android.net.Uri, s: String?, a: Array<String>?) = 0
        override fun getType(uri: android.net.Uri) = "image/jpeg"
        override fun query(uri: android.net.Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = android.database.MatrixCursor(p).apply {
            rows.forEachIndexed { i, r -> if (r.getAsString("_display_name") == a!![0] && r.getAsString("relative_path") + "/" == a[1]) addRow(arrayOf(i)) }
        }
        companion object { val rows = mutableListOf<android.content.ContentValues>() }
    }

    private val written = ByteArrayOutputStream()
    private fun gallery() {
        Gallery.rows.clear(); Robolectric.setupContentProvider(Gallery::class.java, MediaStore.AUTHORITY)
        val target = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        shadowOf(app.contentResolver).registerOutputStream(android.net.Uri.withAppendedPath(target, "1"), written)
    }

    @Test fun triesTheLargestFirst() {
        val a = Covers.addresses(video("dQw4w9WgXcQ", "https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg"))
        assertTrue(a[0].endsWith("/oardefault.jpg")); assertTrue(a[1].endsWith("/maxresdefault.jpg")); assertTrue(a.last().endsWith("/mqdefault.jpg"))
        assertEquals("https://lh3.googleusercontent.com/abc=w1200-h1200-l90-rj", Covers.addresses(video("dQw4w9WgXcQ", "https://lh3.googleusercontent.com/abc=w544-h544-l90-rj"))[0])
        assertNull(Covers.type("<!DOCTYPE html>".toByteArray())); assertEquals("webp", Covers.type("RIFF1234WEBPVP8 ".toByteArray()))
    }

    @Test fun savesToTheGalleryOnce() {
        gallery(); val jpg = byteArrayOf(-1, -40, -1, 7)
        repeat(2) { Media.saveImage(app, jpg, "A/B: Song?", "jpg", "My: list") }
        val r = Gallery.rows.single()
        assertEquals("A B  Song.jpg", r.getAsString("_display_name")); assertEquals("image/jpeg", r.getAsString("mime_type"))
        assertEquals("Pictures/TKPlay/My  list", r.getAsString("relative_path")); assertEquals(0, r.getAsInteger("is_pending"))
        assertArrayEquals(jpg, written.toByteArray())
    }

    @Test fun downloadsARealCover() = runBlocking {
        assumeTrue(System.getProperty("tkplay.live") != null)
        gallery(); val said = mutableListOf<String>()
        val listen = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { Downloads.messages.collect(said::add) }
        Covers.save(app, listOf(video("dQw4w9WgXcQ")))
        withTimeout(30_000) { while (said.size < 2) kotlinx.coroutines.delay(50) }
        listen.cancel(); println(said)
        assertEquals("jpg", Covers.type(written.toByteArray())); assertTrue("${written.size()}", written.size() > 50_000)
    }
}
