package io.github.riki137.notegram.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.activity.compose.LocalActivity
import androidx.media3.common.MediaItem
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import io.github.riki137.notegram.FileInfo
import io.github.riki137.notegram.Repo
import io.github.riki137.notegram.saveFile
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage

@Composable
fun Viewer(files: List<FileInfo>, first: FileInfo, close: () -> Unit) {
    val context = LocalContext.current
    val pager = rememberPagerState(files.indexOf(first).coerceAtLeast(0)) { files.size }
    var bar by remember { mutableStateOf(true) }
    BackHandler(onBack = close)
    LightBars()
    Box(Modifier.fillMaxSize().background(Color(0xFF0B0E0F))) {
        HorizontalPager(pager, key = { files[it].id }, beyondViewportPageCount = 1) { i ->
            val f = files[i]
            if (f.isVideo) Video(f, playing = pager.settledPage == i, first = f.id == first.id) { bar = it } else Photo(f) { bar = !bar }
        }
        val f = files.getOrNull(pager.currentPage)
        if (bar && f != null) {
            Row(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xB0000000), Color.Transparent)))
                    .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(close) { Icon(Icons.back.value, "Close", tint = Color.White) }
                Text(f.name, Modifier.weight(1f).padding(horizontal = 6.dp), Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton({ save(context, f) }) { Icon(Icons.download.value, "Save file", tint = Color.White) }
            }
        }
    }
}

fun save(context: android.content.Context, f: FileInfo) {
    saveFile(context, f)
    say(context, "Saving to Downloads")
}

@Composable
private fun Photo(f: FileInfo, tap: () -> Unit) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    // Not every phone can show every format. The thumbnail always works.
    if (failed) return AsyncImage(Repo.api.thumb(f), f.name, Modifier.fillMaxSize())
    ZoomableAsyncImage(
        ImageRequest.Builder(context).data(Repo.api.file(f))
            .placeholderMemoryCacheKey(if (f.has_thumb) Repo.api.thumb(f) else null)
            .listener(onError = { _, _ -> failed = f.has_thumb }).build(),
        f.name,
        Modifier.fillMaxSize(),
        onClick = { tap() },
    )
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun Video(f: FileInfo, playing: Boolean, first: Boolean, controls: (Boolean) -> Unit) {
    val context = LocalContext.current
    val player = remember(f.id) {
        val source = DefaultMediaSourceFactory(OkHttpDataSource.Factory(Repo.api.http))
        ExoPlayer.Builder(context).setMediaSourceFactory(source).build().apply {
            setMediaItem(MediaItem.fromUri(Repo.api.file(f)))
            playWhenReady = first
            prepare()
        }
    }
    DisposableEffect(player) { onDispose(player::release) }
    LaunchedEffect(playing) { if (!playing) player.pause() }
    AndroidView(
        {
            PlayerView(it).apply {
                this.player = player
                keepScreenOn = true
                setShowNextButton(false)
                setShowPreviousButton(false)
                setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v -> controls(v == android.view.View.VISIBLE) })
            }
        },
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
    )
}

/** White status bar icons on the dark viewer. */
@Composable
private fun LightBars() {
    val view = LocalView.current
    val window = LocalActivity.current!!.window
    DisposableEffect(Unit) {
        val bars = WindowCompat.getInsetsController(window, view)
        val status = bars.isAppearanceLightStatusBars
        val navigation = bars.isAppearanceLightNavigationBars
        bars.isAppearanceLightStatusBars = false
        bars.isAppearanceLightNavigationBars = false
        onDispose {
            bars.isAppearanceLightStatusBars = status
            bars.isAppearanceLightNavigationBars = navigation
        }
    }
}
