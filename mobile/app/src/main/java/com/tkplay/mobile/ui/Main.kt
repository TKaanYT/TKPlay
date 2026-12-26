package com.tkplay.mobile.ui

import com.tkplay.mobile.data.tx
import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Handyman
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Media
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.player.PlayerState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

@Composable
fun TKPlayApp() {
    val data by Store.data.collectAsStateWithLifecycle()
    TKPlayTheme(data.settings) {
        val tab by Nav.tab.collectAsStateWithLifecycle()
        val playerOpen by Nav.playerOpen.collectAsStateWithLifecycle()
        val now by PlayerState.now.collectAsStateWithLifecycle()
        val snack = remember { SnackbarHostState() }
        val context = LocalContext.current
        val look = LocalLook.current

        LaunchedEffect(Unit) {
            Media.dropMissing(context)
            // If the read permission is already there, downloads left from an earlier installation are recognized too.
            if (mayRead(context, Kind.AUDIO)) runCatching { Media.adopt(context) }
        }
        LaunchedEffect(Unit) { Downloads.messages.collectLatest { snack.currentSnackbarData?.dismiss(); snack.showSnackbar(it) } }
        // Permission for the lock screen buttons and the download notification is asked when it is first needed.
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        val needsNotice = now.track != null || data.downloads.isNotEmpty()
        LaunchedEffect(needsNotice) {
            if (needsNotice && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        BackHandler(tab != Tab.SEARCH && !playerOpen) { Nav.tab.value = Tab.SEARCH }
        val pip by Nav.pip.collectAsStateWithLifecycle()

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Backdrop(data.settings)
            CompositionLocalProvider(LocalCovered provides (playerOpen && now.track != null)) {
            Scaffold(
                containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground,
                snackbarHost = { SnackbarHost(snack) },
                bottomBar = {
                    Column(Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.94f))) {
                        UpdateCard()
                        AnimatedVisibility(now.track != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) { MiniPlayer() }
                        NavigationBar(containerColor = Color.Transparent) {
                            val busy = data.downloads.size
                            listOf(
                                Triple(Tab.SEARCH, Icons.Rounded.Search, tx("Search", "Ara")),
                                Triple(Tab.LIBRARY, Icons.Rounded.LibraryMusic, tx("Library", "Kitaplık")),
                                Triple(Tab.DOWNLOADS, Icons.Rounded.Download, tx("Downloads", "İndirmeler")),
                                Triple(Tab.TOOLS, Icons.Rounded.Handyman, tx("Tools", "Araçlar")),
                                Triple(Tab.REMOTE, Icons.Rounded.Computer, tx("Remote", "Kumanda")),
                            ).forEach { (t, icon, label) ->
                                NavigationBarItem(
                                    selected = tab == t,
                                    onClick = {
                                        // Touching the open tab again goes back to its beginning.
                                        if (tab == t) { Nav.playlist.value = null; Nav.tool.value = null; Nav.browsing.value = false }
                                        Nav.tab.value = t
                                    },
                                    icon = {
                                        BadgedBox({ if (t == Tab.DOWNLOADS && busy > 0) Badge(containerColor = look.gold, contentColor = Color.Black) { Text("$busy") } }) {
                                            Icon(icon, null)
                                        }
                                    },
                                    label = { Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.onBackground,
                                        indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                        unselectedIconColor = look.dim, unselectedTextColor = look.dim,
                                    ),
                                )
                            }
                        }
                    }
                },
            ) { pad ->
                Box(
                    // The bottom bar's space shouldn't be added to the keyboard's a second time.
                    Modifier.fillMaxSize().padding(bottom = pad.calculateBottomPadding()).consumeWindowInsets(PaddingValues(bottom = pad.calculateBottomPadding())).statusBarsPadding(),
                ) {
                    AnimatedContent(tab, transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(90)) }, label = "sekme") {
                        when (it) {
                            Tab.SEARCH -> SearchScreen()
                            Tab.LIBRARY -> LibraryScreen()
                            Tab.DOWNLOADS -> DownloadsScreen()
                            Tab.TOOLS -> ToolsScreen()
                            Tab.REMOTE -> RemoteScreen()
                        }
                    }
                }
            }
            }
            AnimatedVisibility(
                (playerOpen || pip) && now.track != null,
                enter = slideInVertically(spring(dampingRatio = 0.9f, stiffness = 380f)) { it },
                exit = slideOutVertically(tween(220)) { it },
            ) { PlayerScreen() }
            if (!pip) Sheets()
            WebFullscreen()
        }
    }
}

@Composable
private fun MiniPlayer() {
    val now by PlayerState.now.collectAsStateWithLifecycle()
    val t = now.track ?: return
    val c = MaterialTheme.colorScheme
    val look = LocalLook.current
    val progress = rememberPosition(!LocalCovered.current).let { if (now.durationMs > 0) it.toFloat() / now.durationMs else 0f }.coerceIn(0f, 1f)
    Row(
        Modifier.padding(horizontal = 8.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(c.surfaceContainerHigh)
            .drawBehind { drawRect(c.primary.copy(alpha = 0.16f), size = Size(size.width * progress, size.height)) }
            .pointerInput(Unit) { detectVerticalDragGestures { _, dy -> if (dy < -12) Nav.playerOpen.value = true } }
            .clickable(onClickLabel = tx("Open player", "Çaları aç")) { Nav.playerOpen.value = true }
            .padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(coverModel(t), Modifier.size(44.dp).clip(RoundedCornerShape(11.dp)), 20.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                now.error ?: t.artist, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (now.error != null) c.error else look.dim,
            )
        }
        IconButton(PlayerState::toggle) {
            if (now.loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
            else Icon(if (now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (now.playing) tx("Pause", "Duraklat") else tx("Play", "Oynat"), Modifier.size(30.dp))
        }
        IconButton(PlayerState::next) { Icon(Icons.Rounded.SkipNext, tx("Next", "Sonraki"), Modifier.size(28.dp)) }
    }
}

/** The play position (ms); followed only on the screen and while [on], updated often while playing. */
@Composable
fun rememberPosition(on: Boolean = true): Long {
    val now by PlayerState.now.collectAsStateWithLifecycle()
    var pos by remember { mutableFloatStateOf(0f) }
    WhileVisible(on, now.playing, now.track?.id, now.durationMs) {
        while (true) {
            pos = PlayerState.positionMs.toFloat()
            delay(if (now.playing) 250 else 1000)
        }
    }
    return pos.toLong()
}
