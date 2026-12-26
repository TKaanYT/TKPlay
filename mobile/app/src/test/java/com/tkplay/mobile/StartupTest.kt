package com.tkplay.mobile

import android.os.Looper
import com.tkplay.mobile.browser.Browser
import com.tkplay.mobile.browser.WebTab
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Engine
import com.tkplay.mobile.engine.Ffmpeg
import com.tkplay.mobile.player.PlayerState
import com.tkplay.mobile.ui.CaptionUi
import com.tkplay.mobile.ui.CopyrightUi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The other tests start parts one by one; this one tries the app's real start. */
@RunWith(RobolectricTestRunner::class)
@Config(application = App::class, sdk = [35])
class StartupTest {
    @Test fun everyPartIsStarted() {
        for (part in listOf(Browser, Downloads, Engine, Ffmpeg, PlayerState, CaptionUi, CopyrightUi))
            assertNotNull("${part.javaClass.simpleName} başlatılmamış", part.javaClass.getDeclaredField("app").apply { isAccessible = true }.get(part))
    }

    @Test fun pagesStopWhenHiddenAndLeaveMemoryWhenAsleep() {
        val t = WebTab(url = "https://example.com")
        val page = Browser.view(t)
        Browser.add(t); Browser.show(true); shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(page).wasOnPauseCalled())
        Browser.show(false)
        assertTrue(shadowOf(page).wasOnPauseCalled())
        Browser.sleep()
        assertTrue(shadowOf(page).wasDestroyCalled()); assertNull(t.view)
        assertTrue("Sekme durmalı", t in Browser.tabs)
        assertNotNull(Browser.view(t))
    }
}
