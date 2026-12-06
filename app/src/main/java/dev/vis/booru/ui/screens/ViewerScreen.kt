package dev.vis.booru.ui.screens

import android.app.Activity
import android.view.ViewGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.geometry.Size
import dev.vis.booru.ui.LastViewed
import me.saket.telephoto.zoomable.ZoomableContentLocation
import me.saket.telephoto.zoomable.zoomable
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.navigation.NavHostController
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import dev.vis.booru.Graph
import dev.vis.booru.R
import dev.vis.booru.data.AppSettings
import dev.vis.booru.data.Everything
import dev.vis.booru.data.Downloader
import dev.vis.booru.data.FeedRegistry
import dev.vis.booru.data.Post
import dev.vis.booru.data.TagCategory
import dev.vis.booru.data.formatDate
import dev.vis.booru.data.humanSize
import dev.vis.booru.ui.LocalHaptics
import dev.vis.booru.ui.Routes
import dev.vis.booru.ui.components.AiBadge
import dev.vis.booru.ui.components.ErrorView
import dev.vis.booru.ui.components.LoadingView
import dev.vis.booru.ui.components.RatingBadge
import dev.vis.booru.ui.components.shareUrl
import dev.vis.booru.ui.copyText
import dev.vis.booru.ui.openUrl
import dev.vis.booru.ui.shareText
import dev.vis.booru.ui.theme.isDarkScheme
import dev.vis.booru.ui.theme.tagColor
import dev.vis.booru.ui.toast
import dev.vis.booru.ui.withToken
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState

private val FavoritePink = Color(0xFFFF5C8A)

/**
 * Full-screen swipeable viewer over a feed (or the favorites list). Swiping near the end of a
 * feed loads the next page, so you can keep going without returning to the grid.
 *
 * Every control lives at the bottom, in thumb reach: a floating toolbar for the post, and for
 * videos a playback pill above it. Tap the media to hide or show them.
 */
@Composable
fun ViewerScreen(nav: NavHostController, settings: AppSettings, feedKey: String, postKey: String) {
    val isFav = feedKey.startsWith(Routes.FAV_FEED)
    val feed = remember(feedKey) { if (isFav) null else FeedRegistry.get(feedKey) }
    val favorites by Graph.favorites.items.collectAsState()

    // Favorites are a snapshot so un-hearting a post doesn't yank it out from under the pager.
    val favSnapshot = remember(feedKey) {
        if (!isFav) emptyList() else {
            val parts = feedKey.split('|', limit = 3)
            filterFavorites(favorites, parts.getOrNull(1).orEmpty(), parts.getOrNull(2).orEmpty())
        }
    }
    val list: List<Post> = if (feed != null) remember(feed.posts, settings) { feed.posts.filter(settings::allows) } else favSnapshot

    var autoLoads by remember(feed, feed?.refreshing) { mutableIntStateOf(0) }
    LaunchedEffect(feed, list.isEmpty(), feed?.loading, feed?.error) {
        if (feed != null && list.isEmpty() && !feed.loading && feed.error == null && !feed.endReached && autoLoads < 20) { autoLoads++; feed.loadMore() }
    }

    var chrome by remember { mutableStateOf(true) }
    ImmersiveMode(hidden = !chrome)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (list.isEmpty()) {
            val err = feed?.error
            when {
                err != null -> ErrorView(dev.vis.booru.data.friendlyError(err), onRetry = { feed.retry() })
                feed != null && (feed.loading || (!feed.endReached && autoLoads < 20)) -> LoadingView()
                else -> ErrorView("This post isn't available any more.", title = "Not found")
            }
            FilledIconButton(
                onClick = { nav.popBackStack() },
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.align(Alignment.BottomCenter).padding(WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues()).padding(bottom = 16.dp),
            ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            return@Box
        }

        val startIndex = remember { list.indexOfFirst { it.key == postKey }.coerceAtLeast(0) }
        val pager = rememberPagerState(initialPage = startIndex) { list.size }
        var info by remember { mutableStateOf(false) }
        // The settled video page's player, so the bottom controls can drive it.
        var player by remember { mutableStateOf<Pair<String, ExoPlayer>?>(null) }
        var muted by remember { mutableStateOf(settings.muted) }
        // Bumped on every control touch so auto-hide waits for the user to stop fiddling.
        var touched by remember { mutableIntStateOf(0) }

        LaunchedEffect(pager.currentPage, list.size) {
            if (feed != null && pager.currentPage >= list.size - 4) feed.loadMore()
            // So the grid can scroll to wherever you ended up.
            list.getOrNull(pager.currentPage)?.let { LastViewed.set(feedKey, it.key) }
        }

        // Controls sit at thumb height, not on the bottom edge. While they show, the media fits in
        // the space above them so nothing is covered; hidden, it gets the whole screen back.
        val density = LocalDensity.current
        val screenDp = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
        val thumbLift = (screenDp * 0.07f).coerceIn(16.dp, 72.dp)
        var controlsPx by remember { mutableIntStateOf(0) }
        val mediaInset by animateDpAsState(
            if (chrome) with(density) { controlsPx.toDp() } else 0.dp,
            MaterialTheme.motionScheme.defaultSpatialSpec(), label = "mediaInset",
        )

        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { list[it].key }) { page ->
            val post = list[page]
            Box(Modifier.fillMaxSize().padding(bottom = mediaInset.coerceAtLeast(0.dp))) { // the spring overshoots past 0
            if (post.isVideo) {
                VideoPage(
                    post, active = pager.settledPage == page, settings = settings, muted = muted,
                    onTap = { chrome = !chrome },
                    onPlayer = { p -> player = post.key to p },
                    onPlayerGone = { p -> if (player?.second === p) player = null },
                )
            } else {
                ImagePage(post, settings, onTap = { chrome = !chrome }, onLongPress = { info = true })
            }
            }
        }

        val current = list.getOrNull(pager.currentPage) ?: list.first()
        val activePlayer = player?.takeIf { it.first == current.key }?.second
        val playback = rememberPlayback(activePlayer)

        // Videos are for watching: once playing, the controls step aside after a few seconds.
        LaunchedEffect(chrome, playback.playing, touched, activePlayer) {
            if (chrome && activePlayer != null && playback.playing && !info) {
                delay(3500)
                chrome = false
            }
        }

        AnimatedVisibility(
            chrome,
            enter = slideInVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) { it / 2 } + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
            exit = slideOutVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) { it / 2 } + fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .onSizeChanged { controlsPx = it.height }
                    .padding(WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues())
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = thumbLift),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PositionChip(current, pager.currentPage + 1, list.size, more = feed != null && !feed.endReached)
                if (activePlayer != null) {
                    PlaybackPill(
                        player = activePlayer, playback = playback, muted = muted,
                        onMute = { muted = !muted; touched++ },
                        onTouch = { touched++ },
                    )
                }
                ViewerToolbar(
                    post = current,
                    onBack = { nav.popBackStack() },
                    onInfo = { info = true },
                )
            }
        }

        if (info) {
            PostInfoSheet(
                post = current,
                searchQuery = feed?.query,
                onDismiss = { info = false },
                onSearch = { q ->
                    info = false
                    nav.navigate(Routes.results(Everything.ID, q))
                },
                onRefine = { q ->
                    info = false
                    nav.navigate(Routes.results(feed?.sourceId ?: Everything.ID, q))
                },
            )
        }
    }
}

/** "#12345 · Danbooru · 3 / 120+": where you are, set just above the controls. */
@Composable
private fun PositionChip(post: Post, index: Int, total: Int, more: Boolean) {
    val source = Graph.sources.get(post.sourceId)
    Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.55f), contentColor = Color.White) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (post.isAi) { AiBadge(); Spacer(Modifier.width(8.dp)) }
            Text(
                listOfNotNull("#${post.id}", source?.name, "$index / $total${if (more) "+" else ""}").joinToString("  ·  "),
                style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The post's actions, as an M3 Expressive floating toolbar. */
@Composable
private fun ViewerToolbar(post: Post, onBack: () -> Unit, onInfo: () -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHaptics.current
    val favKeys by Graph.favorites.keys.collectAsState()
    val fav = post.key in favKeys
    var menu by remember { mutableStateOf(false) }
    HorizontalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(),
    ) {
        IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        IconToggleButton(
            checked = fav,
            onCheckedChange = { haptics.toggle(Graph.favorites.toggle(post)) },
            shapes = IconButtonDefaults.toggleableShapes(),
            colors = IconButtonDefaults.iconToggleButtonColors(checkedContentColor = FavoritePink),
        ) { Icon(if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (fav) "Remove from favorites" else "Add to favorites") }
        IconButton(onClick = { haptics.confirm(); Downloader.download(context, post) }, shapes = IconButtonDefaults.shapes()) {
            Icon(Icons.Rounded.Download, "Download")
        }
        IconButton(onClick = onInfo, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Info, "Details") }
        IconButton(onClick = { shareText(context, post.shareUrl()) }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Share, "Share") }
        Box {
            IconButton(onClick = { menu = true }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.MoreVert, "More") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                val page = Graph.sources.get(post.sourceId)?.postPageUrl(post.id)
                if (page != null) DropdownMenuItem(text = { Text("Open in browser") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) }, onClick = {
                    menu = false; openUrl(context, page)
                })
                DropdownMenuItem(text = { Text("Copy file link") }, leadingIcon = { Icon(Icons.Rounded.Link, null) }, onClick = {
                    menu = false; copyText(context, post.fileUrl ?: post.sampleUrl.orEmpty())
                })
                DropdownMenuItem(text = { Text("Copy tags") }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) }, onClick = {
                    menu = false; copyText(context, post.tags.joinToString(" "))
                })
            }
        }
    }
}

/** Live playback state of an [ExoPlayer], for Compose. */
@Stable
private class Playback {
    var playing by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var videoWidth by mutableIntStateOf(0)
    var videoHeight by mutableIntStateOf(0)
}

@Composable
private fun rememberPlayback(player: Player?): Playback {
    val state = remember(player) { Playback() }
    if (player == null) return state
    DisposableEffect(player) {
        fun sync() {
            state.playing = player.isPlaying
            state.buffering = player.playbackState == Player.STATE_BUFFERING
            state.duration = player.duration.coerceAtLeast(0L)
            state.position = player.currentPosition.coerceAtLeast(0L)
            state.videoWidth = (player.videoSize.width * player.videoSize.pixelWidthHeightRatio).toInt()
            state.videoHeight = player.videoSize.height
        }
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) = sync()
        }
        sync()
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(player, state.playing) {
        while (state.playing) {
            state.position = player.currentPosition.coerceAtLeast(0L)
            delay(200)
        }
    }
    return state
}

/** Play/pause, a scrubber and mute, in a pill that sits above the toolbar. */
@Composable
private fun PlaybackPill(player: Player, playback: Playback, muted: Boolean, onMute: () -> Unit, onTouch: () -> Unit) {
    val haptics = LocalHaptics.current
    var scrub by remember { mutableFloatStateOf(-1f) }
    val duration = playback.duration
    val shown = if (scrub >= 0f) (scrub * duration).toLong() else playback.position
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 6.dp,
        modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledIconButton(
                onClick = {
                    haptics.tick(); onTouch()
                    if (player.isPlaying) player.pause() else {
                        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                        player.play()
                    }
                },
                shapes = IconButtonDefaults.shapes(),
            ) {
                Icon(if (playback.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playback.playing) "Pause" else "Play")
            }
            Text(formatTime(shown), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 8.dp, end = 6.dp))
            Slider(
                value = if (duration > 0) (if (scrub >= 0f) scrub else playback.position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                onValueChange = { scrub = it; onTouch() },
                onValueChangeFinished = {
                    if (scrub >= 0f && duration > 0) player.seekTo((scrub * duration).toLong())
                    scrub = -1f
                },
                enabled = duration > 0,
                modifier = Modifier.weight(1f),
            )
            Text(formatTime(duration), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 6.dp, end = 4.dp))
            IconToggleButton(
                checked = muted,
                onCheckedChange = { haptics.toggle(!muted); onMute() },
                shapes = IconButtonDefaults.toggleableShapes(),
            ) { Icon(if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, if (muted) "Unmute" else "Mute") }
        }
    }
}

private fun formatTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun ImagePage(post: Post, settings: AppSettings, onTap: () -> Unit, onLongPress: () -> Unit) {
    val context = LocalContext.current
    val url = post.viewerUrl(settings.originalInViewer)
    // The grid cached the thumbnail under its URL; show it instantly while the full image loads.
    val thumb = if (settings.hdThumbs) post.sampleUrl ?: post.previewUrl else post.previewUrl ?: post.sampleUrl
    val request = remember(url) { ImageRequest.Builder(context).data(url).placeholderMemoryCacheKey(thumb).build() }
    val zoom = rememberZoomableImageState(rememberZoomableState(zoomSpec = ZoomSpec(maxZoomFactor = 8f)))
    Box(Modifier.fillMaxSize()) {
        ZoomableAsyncImage(
            model = request,
            contentDescription = post.tags.take(8).joinToString(" "),
            state = zoom,
            contentScale = ContentScale.Fit,
            onClick = { onTap() },
            onLongClick = { onLongPress() },
            modifier = Modifier.fillMaxSize(),
        )
        if (!zoom.isImageDisplayed) {
            LoadingIndicator(Modifier.align(Alignment.Center).size(48.dp), color = Color.White)
        }
    }
}

/**
 * A video page. ExoPlayer's own controller is off: playback is driven from the bottom pill, so
 * nothing of the player's sits under (or fights with) the app's controls. Tap toggles the
 * controls. It zooms like an image: pinch, double-tap, or double-tap and drag with one finger.
 */
@Composable
private fun VideoPage(
    post: Post,
    active: Boolean,
    settings: AppSettings,
    muted: Boolean,
    onTap: () -> Unit,
    onPlayer: (ExoPlayer) -> Unit,
    onPlayerGone: (ExoPlayer) -> Unit,
) {
    val url = post.playableUrl()
    if (!active || url == null) {
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = { onTap() }) }, contentAlignment = Alignment.Center) {
            AsyncImage(post.sampleUrl ?: post.previewUrl, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            if (url == null) Text("No playable file", color = Color.White)
        }
        return
    }
    val context = LocalContext.current
    val haptics = LocalHaptics.current
    val player = remember(url) {
        val ds = OkHttpDataSource.Factory(Graph.api.client).setUserAgent(Graph.api.userAgent)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ds))
            .build().apply {
                setMediaItem(MediaItem.fromUri(url))
                repeatMode = Player.REPEAT_MODE_ONE
                volume = if (muted) 0f else 1f
                prepare()
                playWhenReady = settings.autoplay
            }
    }
    LaunchedEffect(player, muted) { player.volume = if (muted) 0f else 1f }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player, lifecycle) {
        onPlayer(player)
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_PAUSE) player.pause() }
        lifecycle.addObserver(obs)
        onDispose {
            lifecycle.removeObserver(obs)
            onPlayerGone(player)
            player.release()
        }
    }
    val playback = rememberPlayback(player)
    val zoom = rememberZoomableState(zoomSpec = ZoomSpec(maxZoomFactor = 6f))
    // Tell the zoom where the picture actually is inside the letterbox, so it pans to its edges.
    // It has to be the size the player draws the video at (fitted to the screen, small videos
    // enlarged), not the video's own size: given a size smaller than the screen, the zoom takes
    // the content to be drawn that small and enlarges it to fit, on top of the player's own fit.
    // Videos smaller than the screen came out zoomed in and cropped.
    var area by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(zoom, playback.videoWidth, playback.videoHeight, area) {
        if (playback.videoWidth > 0 && playback.videoHeight > 0 && area.width > 0 && area.height > 0) {
            val fit = minOf(area.width.toFloat() / playback.videoWidth, area.height.toFloat() / playback.videoHeight)
            zoom.setContentLocation(
                ZoomableContentLocation.scaledInsideAndCenterAligned(Size(playback.videoWidth * fit, playback.videoHeight * fit)),
            )
        }
    }

    Box(Modifier.fillMaxSize().onSizeChanged { area = it }) {
        AndroidView(
            factory = { ctx ->
                (android.view.LayoutInflater.from(ctx).inflate(R.layout.zoomable_player, null, false) as PlayerView).apply {
                    this.player = player
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    keepScreenOn = true
                }
            },
            // Telephoto owns the touches: tap, pinch, double-tap and double-tap-and-drag zoom; at
            // 1x horizontal swipes still reach the pager.
            modifier = Modifier.fillMaxSize().zoomable(zoom, onClick = { onTap() }),
        )
        if (playback.buffering) LoadingIndicator(Modifier.align(Alignment.Center).size(56.dp), color = Color.White)
    }
}

@Composable
private fun ImmersiveMode(hidden: Boolean) {
    val view = LocalView.current
    val window = (view.context as? Activity)?.window ?: return
    val controller = remember(window) { WindowCompat.getInsetsController(window, view) }
    LaunchedEffect(hidden) {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (hidden) controller.hide(WindowInsetsCompat.Type.systemBars()) else controller.show(WindowInsetsCompat.Type.systemBars())
    }
    DisposableEffect(Unit) {
        // Light status-bar icons over the black viewer; the theme puts them back on exit.
        val wasLight = controller.isAppearanceLightStatusBars
        controller.isAppearanceLightStatusBars = false
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.isAppearanceLightStatusBars = wasLight
        }
    }
}

/** A post's stats, source and grouped tags; tap a tag to search it. Shared by the viewer and the grids' radial menu. */
@Composable
/**
 * [onSearch] opens a tag on its own (searched across every site); [onRefine] adds a tag to, or
 * excludes it from, [searchQuery] and stays on the site that search came from.
 */
fun PostInfoSheet(post: Post, searchQuery: String?, onDismiss: () -> Unit, onSearch: (String) -> Unit, onRefine: (String) -> Unit = onSearch) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dark = isDarkScheme()
    // Gelbooru.com only sends flat tags; look up their types so artists and characters group properly.
    var typed by remember(post.key) { mutableStateOf(post) }
    LaunchedEffect(post.key) {
        if (post.tagGroups == null) Graph.sources.get(post.sourceId)?.let { s ->
            typed = runCatching { Graph.api.withTagTypes(s, listOf(post)).first() }.getOrDefault(post)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Post #${post.id}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (post.isAi) { AiBadge(); Spacer(Modifier.width(6.dp)) }
                RatingBadge(post.rating)
                Spacer(Modifier.width(6.dp))
                Text(post.rating.label, style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                post.score?.let { Stat(Icons.Rounded.Star, "$it") }
                post.favCount?.let { Stat(Icons.Rounded.Favorite, "$it") }
                if (post.width > 0) Text("${post.width}×${post.height}", style = MaterialTheme.typography.bodyMedium)
                if (post.extension.isNotBlank()) Text(post.extension.uppercase(), style = MaterialTheme.typography.bodyMedium)
                post.fileSize?.let { Text(humanSize(it), style = MaterialTheme.typography.bodyMedium) }
            }
            post.createdAt?.let {
                Text(formatDate(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
            post.source?.takeIf { it.isNotBlank() }?.let { src ->
                Surface(
                    onClick = { if (src.startsWith("http")) openUrl(context, src) else copyText(context, src) },
                    shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Link, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(src, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Text(
                "Tap a tag to search it. Long-press for more.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val groups: List<Pair<TagCategory?, List<String>>> =
                typed.tagGroups?.map { it.key to it.value } ?: listOf(null to typed.tags)
            groups.forEach { (cat, tags) ->
                if (cat != null) {
                    Text(cat.label, style = MaterialTheme.typography.titleSmall, color = tagColor(cat, dark), modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
                } else Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    tags.forEach { tag ->
                        TagChip(
                            tag = tag, color = tagColor(cat, dark),
                            onClick = { onSearch(tag) },
                            onAddToSearch = searchQuery?.let { q -> { onRefine(withToken(q, tag)) } },
                            onExclude = searchQuery?.let { q -> { onRefine(withToken(q, "-$tag")) } },
                            onBlacklist = { scope.launch { Graph.settings.addToBlacklist(tag); toast(context, "Blacklisted $tag") } },
                            onCopy = { copyText(context, tag) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Stat(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun TagChip(
    tag: String,
    color: Color,
    onClick: () -> Unit,
    onAddToSearch: (() -> Unit)?,
    onExclude: (() -> Unit)?,
    onBlacklist: () -> Unit,
    onCopy: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = color.copy(alpha = 0.14f),
            contentColor = color,
            modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = { menu = true }),
        ) {
            Text(tag.replace('_', ' '), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Search “$tag”") }, onClick = { menu = false; onClick() })
            onAddToSearch?.let { f -> DropdownMenuItem(text = { Text("Add to current search") }, onClick = { menu = false; f() }) }
            onExclude?.let { f -> DropdownMenuItem(text = { Text("Exclude from current search") }, onClick = { menu = false; f() }) }
            DropdownMenuItem(text = { Text("Blacklist") }, onClick = { menu = false; onBlacklist() })
            DropdownMenuItem(text = { Text("Copy") }, onClick = { menu = false; onCopy() })
        }
    }
}
