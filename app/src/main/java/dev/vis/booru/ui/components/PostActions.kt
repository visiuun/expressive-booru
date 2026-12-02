package dev.vis.booru.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import dev.vis.booru.Graph
import dev.vis.booru.data.Downloader
import dev.vis.booru.data.Post
import dev.vis.booru.ui.LocalHaptics
import dev.vis.booru.ui.copyText
import dev.vis.booru.ui.openUrl
import dev.vis.booru.ui.shareText
import dev.vis.booru.ui.toast

/** The post's page on its site, falling back to the file itself. */
fun Post.shareUrl(): String = Graph.sources.get(sourceId)?.postPageUrl(id) ?: fileUrl ?: sampleUrl.orEmpty()

/**
 * The radial menu every post grid shares, clockwise from the top: details, share, open in
 * browser, copy link, download (lower left), favorite (upper left).
 */
@Composable
fun rememberPostRadialItems(onInfo: (Post) -> Unit): (Post) -> List<RadialItem> {
    val context = LocalContext.current
    val haptics = LocalHaptics.current
    val favKeys: State<Set<String>> = Graph.favorites.keys.collectAsState()
    val info = rememberUpdatedState(onInfo)
    return remember(context, haptics) {
        { post ->
            val fav = post.key in favKeys.value
            // Clockwise from the top. Favorite and download sit on the left, favorite above download.
            listOf(
                RadialItem(Icons.Rounded.Info, "Details") { info.value(post) },
                RadialItem(Icons.Rounded.Share, "Share") { shareText(context, post.shareUrl()) },
                RadialItem(Icons.AutoMirrored.Rounded.OpenInNew, "Open in browser") {
                    Graph.sources.get(post.sourceId)?.let { openUrl(context, it.postPageUrl(post.id)) }
                },
                RadialItem(Icons.Rounded.Link, "Copy link") { copyText(context, post.shareUrl()) },
                RadialItem(Icons.Rounded.Download, "Download") { Downloader.download(context, post) },
                RadialItem(if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (fav) "Remove from favorites" else "Add to favorites", active = fav) {
                    val now = Graph.favorites.toggle(post)
                    haptics.toggle(now)
                    toast(context, if (now) "Added to favorites" else "Removed from favorites")
                },
            )
        }
    }
}
