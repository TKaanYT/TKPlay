package com.tkplay.mobile.player

import android.content.Context
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver

/** The headphone button: pressed while the app is closed, the last song continues where it stopped. */
@UnstableApi
class PlayButton : MediaButtonReceiver() {
    override fun shouldStartForegroundService(context: Context, intent: Intent) = LastQueue.exists(context)
}
