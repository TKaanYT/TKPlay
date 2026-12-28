package com.tkplay.mobile

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.tkplay.mobile.browser.Browser
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.tx
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Ffmpeg
import com.tkplay.mobile.player.PlaybackService
import com.tkplay.mobile.player.PlayerState
import com.tkplay.mobile.ui.CaptionUi
import com.tkplay.mobile.ui.ConvertUi
import com.tkplay.mobile.ui.CopyrightUi
import com.tkplay.mobile.ui.Nav
import com.tkplay.mobile.ui.RecognizeUi
import com.tkplay.mobile.ui.Tab
import com.tkplay.mobile.ui.Tool
import com.tkplay.mobile.ui.ToolUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** Choosing a file from the phone: the normal way, on a phone without a file app, and when Android closed TKPlay meanwhile. */
@RunWith(RobolectricTestRunner::class)
@Config(application = PickerTest.TestApp::class, sdk = [34], qualifiers = "w360dp-h806dp-xhdpi")
class PickerTest {
    class TestApp : Application() {
        override fun onCreate() {
            super.onCreate()
            shadowOf(this).declareComponentUnbindable(ComponentName(this, PlaybackService::class.java))
            Store.init(this); Store.settings { it.copy(language = System.getProperty("tkplay.lang") ?: "tr") }; Downloads.init(this); PlayerState.init(this); Browser.init(this); CopyrightUi.init(this); CaptionUi.init(this)
            Ffmpeg.init(this); Ffmpeg.testBinary = "no-ffmpeg-here"
        }
    }

    private lateinit var screen: ActivityController<MainActivity>

    private fun settle(ms: Long = 1000) = repeat((ms / 16).toInt()) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(16))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun root(v: View): View? = if (v is RootForTest) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { root(g.getChildAt(it)) } }

    private fun tap(text: String) {
        fun walk(n: SemanticsNode): SemanticsNode? =
            if (n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }?.trim() == text && n.config.getOrNull(SemanticsActions.OnClick) != null) n
            else n.children.firstNotNullOfOrNull(::walk)
        val node = walk((root(screen.get().window.decorView) as RootForTest).semanticsOwner.rootSemanticsNode)
        assertNotNull("No button: $text", node)
        node!!.config[SemanticsActions.OnClick].action!!.invoke()
        settle(100)
    }

    private val buttons get() = listOf(
        Triple(Tool.RECOGNIZE, tx("Find from a file", "Dosyadan bul"), RecognizeUi as ToolUi),
        Triple(Tool.COPYRIGHT, tx("Choose file", "Dosya seç"), CopyrightUi),
        Triple(Tool.CAPTIONS, tx("Open file", "Dosya aç"), CaptionUi),
        Triple(Tool.CONVERT, tx("Choose files", "Dosya seç"), ConvertUi),
    )

    private fun song(n: Int) = Uri.parse("content://files/song$n")

    /** Waits for the background work: it runs on real threads. */
    private fun finish(ui: ToolUi) {
        val end = System.nanoTime() + 10_000_000_000
        fun done() = if (ui === ConvertUi) ConvertUi.files.isNotEmpty() else ui.busy == null
        while (!done() && System.nanoTime() < end) { Thread.sleep(20); settle(32) }
    }

    @Test fun choosingFiles() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        buttons.indices.forEach { i -> shadowOf(app.contentResolver).registerInputStreamSupplier(song(i)) { ByteArray(4000).inputStream() } }

        screen = Robolectric.buildActivity(MainActivity::class.java).setup(); settle()
        buttons.forEachIndexed { i, (tool, button, ui) ->
            Nav.openTool(tool); settle(); tap(button)
            val asked = shadowOf(screen.get()).nextStartedActivityForResult
            assertNotNull("$tool opened nothing", asked)
            shadowOf(screen.get()).receiveResult(asked.intent, Activity.RESULT_OK, Intent().setData(song(i)))
            settle(200); finish(ui)
            if (tool == Tool.CONVERT) assertEquals(song(i), ConvertUi.files.single().first) else assertNotNull("$tool did nothing with the file", ui.error)
            ui.error = null
        }
        println("PICKER normal ok")

        // Android closes TKPlay while the file app is open, and starts it again with the chosen file.
        buttons.forEachIndexed { i, (tool, button, ui) ->
            ConvertUi.files.clear(); Nav.openTool(tool); settle(); tap(button)
            val code = shadowOf(screen.get()).nextStartedActivityForResult.requestCode
            val kept = Bundle()
            screen.pause().stop().saveInstanceState(kept).destroy(); settle(200)
            Nav.tab.value = Tab.SEARCH; Nav.tool.value = null
            screen = Robolectric.buildActivity(MainActivity::class.java).create(kept).start().restoreInstanceState(kept)
            screen.get().activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, Intent().setData(song(i)))
            screen.postCreate(kept).resume().visible(); settle(); finish(ui)
            assertEquals("The app went back to its first screen", tool, Nav.tool.value)
            if (tool == Tool.CONVERT) assertEquals(song(i), ConvertUi.files.single().first) else assertNotNull("$tool lost the file", ui.error)
            ui.error = null
        }
        println("PICKER restart ok")

        shadowOf(app).checkActivities(true)
        buttons.forEach { (tool, button, _) -> Nav.openTool(tool); settle(); tap(button) }
        println("PICKER no file app ok")
        shadowOf(app).checkActivities(false)

        // A film chosen as a subtitle file must not fill the memory.
        val film = Uri.parse("content://files/film")
        shadowOf(app.contentResolver).registerInputStreamSupplier(film) { object : java.io.InputStream() { override fun read() = 0; override fun read(b: ByteArray, off: Int, len: Int) = len } }
        CaptionUi.file(film); finish(CaptionUi)
        assertEquals(tx("This file is too big to be a text file.", "Bu dosya metin dosyası olamayacak kadar büyük."), CaptionUi.error)
        println("PICKER big file ok")
    }
}
