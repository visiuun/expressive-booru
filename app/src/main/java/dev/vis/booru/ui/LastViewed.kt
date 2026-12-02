package dev.vis.booru.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import dev.vis.booru.data.Post
import kotlinx.coroutines.flow.first

/** The post the viewer was last showing, so the grid you return to can scroll to it. */
object LastViewed {
    private var feedKey: String? = null
    private var postKey: String? = null

    fun set(feed: String, post: String) {
        feedKey = feed
        postKey = post
    }

    /** The post key for [feed], once: later calls return null until the viewer sets it again. */
    fun take(feed: String): String? {
        if (feedKey != feed) return null
        return postKey.also { feedKey = null; postKey = null }
    }
}

/**
 * When coming back from the viewer, brings the last viewed post of [feedKey] into view (about a
 * third of the way down) if it isn't already on screen.
 */
@Composable
fun ScrollToLastViewed(feedKey: String, posts: List<Post>, grid: LazyStaggeredGridState) {
    val current = rememberUpdatedState(posts)
    LaunchedEffect(feedKey) {
        val key = LastViewed.take(feedKey) ?: return@LaunchedEffect
        val index = current.value.indexOfFirst { it.key == key }
        if (index < 0) return@LaunchedEffect
        snapshotFlow { grid.layoutInfo.totalItemsCount }.first { it > 0 }
        val info = grid.layoutInfo
        val shown = info.visibleItemsInfo.firstOrNull { it.index == index }
        val fullyVisible = shown != null && shown.offset.y >= info.viewportStartOffset &&
            shown.offset.y + shown.size.height <= info.viewportEndOffset
        if (fullyVisible) return@LaunchedEffect
        grid.scrollToItem(index)
        grid.scrollBy(-info.viewportSize.height / 3f)
    }
}
