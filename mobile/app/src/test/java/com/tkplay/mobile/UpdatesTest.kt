package com.tkplay.mobile

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Latest
import com.tkplay.mobile.engine.Update
import com.tkplay.mobile.engine.UpdateResult
import com.tkplay.mobile.engine.Updates
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import java.io.File
import java.net.InetSocketAddress

/** Updates from a server with the same addresses as GitHub. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class UpdatesTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val github = Updates.releases
    private val real = Updates.isTKPlay
    private var latest: String? = null
    private val hits = mutableListOf<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val path = x.requestURI.path
            hits += path
            val body = when {
                path == "/latest/download/latest.json" -> latest?.toByteArray()
                path == "/download/v9.9.9/TKPlay_9.9.9_android.apk" -> "good".repeat(50_000).toByteArray()
                path == "/download/v9.9.8/TKPlay_9.9.8_android.apk" -> "bad".toByteArray()
                else -> null
            }
            if (body == null) x.sendResponseHeaders(404, -1) else { x.sendResponseHeaders(200, body.size.toLong()); x.responseBody.use { it.write(body) } }
            x.close()
        }
        start()
    }

    @Before fun start() {
        ShadowBuild.setSupportedAbis(arrayOf("arm64-v8a", "armeabi-v7a"))
        Store.init(app); Downloads.init(app); Updates.init(app)
        Updates.releases = "http://127.0.0.1:${server.address.port}"
        Updates.isTKPlay = { it.exists() && it.readText().startsWith("good") }
    }

    @After fun stop() { server.stop(0); Updates.releases = github; Updates.isTKPlay = real; Updates.found.value = null }

    @Test fun comparesVersionsAsNumbers() {
        assertTrue(Updates.isNewer("1.8.20", "1.8.9")); assertTrue(Updates.isNewer("1.10.0", "1.9.30"))
        listOf("1.8.20", "1.8.19", "2.0", "../2.0.0", "v2.0.0", "").forEach { assertFalse(it, Updates.isNewer(it, "1.8.20")) }
    }

    @Test fun downloadsANewVersionOnce() = runBlocking {
        latest = """{"version":"9.9.9","notes":{"en":"New things","tr":"Yenilikler"},"signature":"for the PC","android":true}"""
        val u = Updates.check()!!
        assertEquals("New things", u.notes)
        assertTrue(u.file!!.readText().startsWith("good"))
        Updates.found.value = null // The app was closed and opened again: the file is still there.
        assertEquals(u.file, Updates.check()!!.file)
        assertEquals(1, hits.count { it.endsWith(".apk") })
    }

    @Test fun ignoresWhatIsNotAnUpdate() = runBlocking {
        assertNull("no update information", Updates.check())
        latest = """{"version":"9.9.9","android":false}"""; assertNull("PC only", Updates.check())
        latest = """{"version":"1.0.0","android":true}"""; assertNull("older", Updates.check())
        latest = """{"version":"9.9.8","android":true}"""
        assertTrue("a broken file", runCatching { Updates.check() }.isFailure)
        assertNull(Updates.found.value)
        assertFalse("not an APK", real(File(app.cacheDir, "x").apply { writeText("good") }))
    }

    @Test fun asksForPermissionThenHandsOver() {
        val apk = File(app.cacheDir, "t.apk").apply { writeText("good") }
        Updates.found.value = Update(Latest("9.9.9"), 100, apk)
        Updates.install()
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, shadowOf(app).nextStartedActivity.action)

        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        Updates.install()
        repeat(200) { if (app.packageManager.packageInstaller.mySessions.isEmpty()) Thread.sleep(10) }
        assertEquals(app.packageName, app.packageManager.packageInstaller.mySessions.single().appPackageName)

        // Android's confirmation screen is opened.
        UpdateResult().onReceive(app, Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION).putExtra(Intent.EXTRA_INTENT, Intent("confirm")))
        assertEquals("confirm", shadowOf(app).nextStartedActivity.action)
    }
}
