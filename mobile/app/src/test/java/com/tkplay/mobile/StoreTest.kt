package com.tkplay.mobile

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.tkplay.mobile.data.AppData
import com.tkplay.mobile.data.DlStatus
import com.tkplay.mobile.data.Download
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.percent
import com.tkplay.mobile.data.tx
import com.tkplay.mobile.engine.Downloads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class StoreTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    /** The language setting changes every text at once; "auto" follows the phone (English in tests). */
    @Test fun languageFollowsTheSetting() {
        Store.init(app)
        fun shown(setting: String): List<String> { Store.settings { it.copy(language = setting) }; return listOf(tx("Download", "İndir"), percent(65), com.tkplay.mobile.data.Fit.PAD.label) }
        assertEquals(listOf("İndir", "%65", "Siyah şerit"), shown("tr"))
        assertEquals(listOf("Download", "65%", "Black bars"), shown("en"))
        shown("tr"); assertEquals("Download", shown("auto").first())
    }

    /** The file of 1.8.13 installed on a phone: downloads and settings must not get lost in the new version. */
    @Test fun readsFileOfPreviousVersion() {
        File(app.filesDir, "tkplay.json").writeText(
            """{"library":[{"id":"content://5","title":"Bir","artist":"A","seconds":200,"webUrl":"https://www.youtube.com/watch?v=dQw4w9WgXcQ","localUri":"content://5","kind":"AUDIO","label":"MP3","addedAt":5}],
            "playlists":[{"id":"p","name":"L","tracks":[]}],"downloads":[{"id":"d","track":{"id":"web:https://youtu.be/aaaaaaaaaaa","title":"İki","webUrl":"https://youtu.be/aaaaaaaaaaa"},"kind":"VIDEO","format":"mp4","quality":720,"status":"PAUSED"}],
            "searches":["x"],"settings":{"theme":"ciel-tempest","amoled":true,"streamHeight":480,"audioFormat":"m4a","audioBitrate":192,"videoHeight":1080,"wifiOnly":true},"deviceId":"abcdefghijklmnopqrst"}"""
        )
        Store.init(app)
        assertEquals("content://5", Store.now.library.single().localUri)
        assertTrue(Store.now.settings.amoled && Store.now.settings.wifiOnly)
        assertEquals("abcdefghijklmnopqrst", Store.now.deviceId)
        assertEquals(Kind.VIDEO, Store.now.downloads.single().kind)
    }

    /** A downloaded song is recognized even when its link is written differently, and isn't downloaded twice. */
    @Test fun downloadedSongIsNotDownloadedAgain() {
        Store.init(app); Downloads.init(app)
        Store.update { AppData(deviceId = it.deviceId) }
        fun web(url: String, title: String = "Firuze", seconds: Long = 0) = Track("web:$url", title, webUrl = url, seconds = seconds)
        Store.addToLibrary(web("https://www.youtube.com/watch?v=dQw4w9WgXcQ").copy(id = "content://1", localUri = "content://1"))
        for (u in listOf("https://youtu.be/dQw4w9WgXcQ?si=abc", "https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RD1", "https://m.youtube.com/watch?v=dQw4w9WgXcQ")) {
            assertEquals(u, "content://1", Store.preferLocal(web(u)).localUri)
            assertTrue(u, Downloads.missing(listOf(web(u)), Kind.AUDIO).isEmpty())
            assertEquals("Video olarak yine indirilebilir", 1, Downloads.missing(listOf(web(u)), Kind.VIDEO).size)
        }
        assertEquals(1, Downloads.missing(listOf(web("https://youtu.be/bbbbbbbbbbb", "Başka")), Kind.AUDIO).size)
        // The same song twice in a list, or already in the queue, is downloaded once.
        val two = listOf(web("https://youtu.be/bbbbbbbbbbb", "Başka"), web("https://www.youtube.com/watch?v=bbbbbbbbbbb", "Başka"))
        assertEquals(1, Downloads.missing(two, Kind.AUDIO).size)
        Store.update { it.copy(downloads = listOf(Download("q", two[0], Kind.AUDIO))) }
        assertTrue(Downloads.missing(two, Kind.AUDIO).isEmpty())
        // After reinstalling, the link of a file found on the phone is unknown: it is recognized by name and length.
        Store.update { AppData(deviceId = it.deviceId, library = listOf(Track("content://9", "Kuzu Kuzu", seconds = 200, localUri = "content://9"))) }
        assertTrue(Downloads.missing(listOf(web("https://youtu.be/ccccccccccc", "Kuzu Kuzu", 201)), Kind.AUDIO).isEmpty())
        assertEquals(1, Downloads.missing(listOf(web("https://youtu.be/ccccccccccc", "Kuzu Kuzu", 260)), Kind.AUDIO).size)
    }

    @Test fun survivesRestartAndBrokenFile() {
        Store.init(app)
        val id = Store.now.deviceId
        assertTrue(id.length in 16..64)
        val web = Track("web:https://y/1", "Bir", webUrl = "https://y/1")
        val file = web.copy(id = "content://1", localUri = "content://1")
        val list = Store.createPlaylist("Liste", listOf(file))
        Store.addToLibrary(file)
        Store.update { it.copy(downloads = listOf(Download("d", web, Kind.AUDIO, status = DlStatus.RUNNING))) }
        // Windows can't rename onto an existing file (Android does); it is deleted first in the test.
        File(app.filesDir, "tkplay.json").delete()
        Store.save()
        Store.init(app)
        assertEquals(id, Store.now.deviceId)
        assertEquals(listOf(file), Store.now.library)
        assertEquals(DlStatus.PAUSED, Store.now.downloads.single().status)
        // For an online track the downloaded file is chosen, for a deleted file the online version.
        assertEquals("content://1", Store.preferLocal(web).localUri)
        Store.update { it.copy(library = emptyList()) }
        assertEquals(null, Store.preferLocal(Store.now.playlists.first { it.id == list.id }.tracks[0]).localUri)

        // A backup doesn't carry the paired PC and the device identity; after restoring, this phone's own stay.
        Store.toggleFavorite(web)
        val backup = Store.backup()
        assertTrue(id !in backup)
        Store.toggleFavorite(web); assertEquals(false, Store.isFavorite(web))
        Store.restore(backup)
        assertTrue(Store.isFavorite(web)); assertEquals(id, Store.now.deviceId)
        assertTrue(runCatching { Store.restore("{bozuk") }.isFailure); assertTrue(Store.isFavorite(web))

        File(app.filesDir, "tkplay.json").writeText("{bozuk")
        Store.init(app)
        assertTrue(Store.now.library.isEmpty())
        assertEquals("{bozuk", File(app.filesDir, "tkplay.json.bozuk").readText())
    }
}
