package dev.vis.booru.ui.components

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import dev.vis.booru.data.WebCookies
import dev.vis.booru.data.WebPrivacy

/** "See page": opens the address a site answered with a web page, so a bot check can be passed or a sign-in made. */
@Composable
fun SeePageButton(url: String, onDone: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, shapes = ButtonDefaults.shapes()) {
        Icon(Icons.Rounded.Visibility, null); Spacer(Modifier.width(8.dp)); Text("See page")
    }
    if (open) WebPageDialog(url, onClose = { open = false }, onDone = { open = false; onDone() })
}

/**
 * The page in an in-app browser. Its cookies are shared with the app ([WebCookies]), so once the
 * page shows API data (or the site lets you in), "Done" retries with the same clearance.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebPageDialog(url: String, onClose: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    var title by remember { mutableStateOf(runCatching { java.net.URI(url).host }.getOrNull() ?: url) }
    var progress by remember { mutableIntStateOf(0) }
    val web = remember {
        WebCookies.remember(url)
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {}
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) { progress = newProgress }
                override fun onReceivedTitle(view: WebView, t: String?) { if (!t.isNullOrBlank()) title = t }
            }
        }
    }
    // With private connections on, the page loads through the app's own encrypted lookups, or not at all.
    var blocked by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (WebPrivacy.enter()) web.loadUrl(url) else blocked = true }
    DisposableEffect(Unit) { onDispose { WebCookies.flush(); web.destroy(); WebPrivacy.exit() } }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Close") } },
                    actions = { IconButton(onClick = { web.reload() }) { Icon(Icons.Rounded.Refresh, "Reload") } },
                )
            },
            bottomBar = {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
                    Text(
                        "Pass the check or sign in here. When the page shows data instead of a check, tap Done to try again.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = { WebCookies.flush(); onDone() },
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    ) { Text("Done, try again") }
                }
            },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                if (progress in 1..99) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                if (blocked) {
                    Text(
                        "This phone's WebView can't use private connections, so the page wasn't opened. Update Android System WebView, or turn off Private connections in Settings to see it.",
                        modifier = Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else AndroidView({ web }, Modifier.fillMaxSize())
            }
        }
    }
}

