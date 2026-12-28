package com.tkplay.mobile

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.tkplay.mobile.browser.Browser
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.player.PlayerState
import com.tkplay.mobile.ui.Nav
import com.tkplay.mobile.ui.TKPlayApp
import com.tkplay.mobile.ui.Tool

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark: the status bar icons stay white even when the phone is in light mode.
        val dark = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(dark, dark)
        if (savedInstanceState == null) handle(intent) else Nav.restore(savedInstanceState)
        setContent { TKPlayApp() }
    }

    /** Android may close the app while a file is being chosen; the same screen must open again to receive the file. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        Nav.save(outState)
    }

    override fun onStart() {
        super.onStart()
        PlayerState.connect()
    }

    /** If the app is left while a video plays, the video continues in a small window. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val now = PlayerState.now.value
        if (Nav.playerOpen.value && now.track?.kind == Kind.VIDEO && now.playing && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
            runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()) }
    }

    override fun onPictureInPictureModeChanged(small: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(small, newConfig)
        Nav.pip.value = small
    }

    override fun onDestroy() {
        Browser.detach()
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        Store.save()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        if (intent.action == Intent.ACTION_SEND) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            Regex("https?://\\S+").find(text)?.let { Nav.openLink(it.value) }
        }
        if (intent.getBooleanExtra(OPEN_PLAYER, false)) Nav.playerOpen.value = true
        when (intent.getStringExtra(OPEN_TAB)) {
            "downloads" -> Nav.openDownloads()
            "recognize" -> Nav.openTool(Tool.RECOGNIZE)
        }
    }

    companion object {
        const val OPEN_PLAYER = "open_player"
        const val OPEN_TAB = "open_tab"
    }
}
