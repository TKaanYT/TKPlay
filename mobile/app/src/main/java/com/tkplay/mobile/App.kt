package com.tkplay.mobile

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.os.Bundle
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.tkplay.mobile.browser.Browser
import com.tkplay.mobile.data.Lang
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.engine.Catalog
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Engine
import com.tkplay.mobile.engine.Ffmpeg
import com.tkplay.mobile.engine.Updates
import com.tkplay.mobile.player.PlayerState
import com.tkplay.mobile.ui.CaptionUi
import com.tkplay.mobile.ui.CopyrightUi
import com.tkplay.mobile.ui.coverLoader
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import kotlin.concurrent.thread

class App : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(Screen)
        Store.init(this)
        Engine.init(this)
        Catalog.init(this)
        Downloads.init(this)
        Updates.init(this)
        PlayerState.init(this)
        Ffmpeg.init(this)
        CopyrightUi.init(this)
        CaptionUi.init(this)
        Browser.init(this)
        // Temporary files left by the Sound Studio, which was removed (1.8.14).
        thread { File(cacheDir, "studyo").deleteRecursively(); File(cacheDir, "kayit.wav").delete() }
    }

    /** The phone's language may have changed. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Lang.apply(Store.now.settings.language)
    }

    override fun newImageLoader(context: PlatformContext) = coverLoader(context)
}

/** Whether the app is on the screen (the small video window counts too). */
object Screen : Application.ActivityLifecycleCallbacks {
    val on = MutableStateFlow(false)
    private var started = 0
    override fun onActivityStarted(a: Activity) { started++; on.value = true }
    override fun onActivityStopped(a: Activity) { started--; on.value = started > 0 }
    override fun onActivityCreated(a: Activity, b: Bundle?) {}
    override fun onActivityResumed(a: Activity) {}
    override fun onActivityPaused(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
    override fun onActivityDestroyed(a: Activity) {}
}
