package dev.vis.booru.ui.screens

import androidx.compose.foundation.clickable
import dev.vis.booru.ui.LocalHaptics
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.key
import androidx.compose.material3.Switch
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import dev.vis.booru.Graph
import dev.vis.booru.data.ApiType
import dev.vis.booru.data.GemmaModel
import androidx.compose.material.icons.rounded.AutoAwesome
import dev.vis.booru.data.AutoSetup
import dev.vis.booru.data.CustomApi
import dev.vis.booru.data.AppSettings
import dev.vis.booru.data.FeedRegistry
import dev.vis.booru.data.Presets
import dev.vis.booru.data.Source
import dev.vis.booru.data.friendlyError
import dev.vis.booru.data.WebPageException
import dev.vis.booru.ui.components.SeePageButton
import dev.vis.booru.ui.Routes
import dev.vis.booru.ui.components.SourceAvatar
import dev.vis.booru.ui.components.SettingsAction
import dev.vis.booru.ui.components.SettingsGroup
import dev.vis.booru.ui.components.SubScreen
import androidx.compose.material3.MaterialShapes
import dev.vis.booru.ui.openUrl
import kotlinx.coroutines.launch

@Composable
fun SourcesScreen(nav: NavHostController, settings: AppSettings) {
    val sources by Graph.sources.items.collectAsState()
    SubScreen(
        "Sites",
        onBack = { nav.popBackStack() },
        actions = {
            var menu by remember { mutableStateOf(false) }
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Restore built-in sites") }, onClick = { menu = false; Graph.sources.restorePresets() })
            }
        },
    ) { m ->
        item {
            SettingsGroup("Your sites", m) { ReorderableSites(sources, settings.activeSourceId, onOpen = { nav.navigate(Routes.sourceEdit(it)) }) }
        }
        item {
            SettingsGroup(null, m) {
                SettingsAction(
                    "Add a site", "Any Gelbooru, Danbooru, e621, Moebooru, Philomena or Shimmie site, or any JSON API with Custom",
                    Icons.Rounded.Add, MaterialShapes.Cookie9Sided, 0, 1, chevron = true,
                ) { nav.navigate(Routes.sourceEdit()) }
            }
        }
        item {
            Text(
                "Tap a site to edit it or add your API key. Drag the handle to reorder; switched-off sites are left out of browsing and Everything. Switch the site you browse from the avatar in the search bar.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = m.padding(horizontal = 8.dp),
            )
        }
    }
}

/** Paste a site's API docs; [AutoSetup] fills in the Custom settings and checks them against the site. */
@Composable
private fun PasteDocsDialog(apiUrl: String, onDismiss: () -> Unit, onDone: (AutoSetup.Result) -> Unit) {
    val scope = rememberCoroutineScope()
    var docs by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val setup = remember { AutoSetup(Graph.api, context.applicationContext) }
    val gemmaProgress by GemmaModel.progress.collectAsState()
    var gemmaReady by remember { mutableStateOf(GemmaModel.isDownloaded(context)) }
    LaunchedEffect(gemmaProgress) { gemmaReady = GemmaModel.isDownloaded(context) }
    var getGemma by remember { mutableStateOf(false) }
    var nano by remember { mutableStateOf<AutoSetup.NanoState?>(null) }
    var downloaded by remember { mutableStateOf<AutoSetup.DownloadProgress?>(null) }
    var askDownload by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { nano = setup.nanoState() }

    fun download() {
        scope.launch {
            downloaded = AutoSetup.DownloadProgress(0)
            setup.downloadNano().collect { downloaded = it }
            nano = setup.nanoState()
        }
    }

    fun start() {
        working = true; error = null
        scope.launch {
            runCatching { setup.run(docs, apiUrl) }
                .onSuccess(onDone)
                .onFailure { error = friendlyError(it) }
            working = false
        }
    }

    if (getGemma) GetGemmaDialog(onDismiss = { getGemma = false })

    if (askDownload) AlertDialog(
        onDismissRequest = { askDownload = false },
        icon = { Icon(Icons.Rounded.AutoAwesome, null) },
        title = { Text("Download Gemini Nano?") },
        text = {
            Text("Android downloads Google's on-device AI once and shares it between apps. It's a large download, so Wi-Fi is best. You can also set up without it: the settings then come from the docs' layout and are checked against the site the same way.")
        },
        confirmButton = { TextButton(onClick = { askDownload = false; download() }) { Text("Download") } },
        dismissButton = { TextButton(onClick = { askDownload = false; start() }) { Text("Set up without it") } },
    )

    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        icon = { Icon(Icons.Rounded.AutoAwesome, null) },
        title = { Text("Set up from documentation") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Paste the site's API documentation. On-device AI (Gemma, or Gemini Nano where your phone has it) reads it, then the settings are checked against a few real posts. Nothing is sent anywhere but the site itself.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    docs, { docs = it; error = null }, label = { Text("API documentation") },
                    enabled = !working, minLines = 6, maxLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (gemmaReady || gemmaProgress?.running == true || gemmaProgress?.error != null) {
                    GemmaStatusLine(gemmaReady, gemmaProgress, onRetry = { getGemma = true }, onRemove = { GemmaModel.delete(context); gemmaReady = false })
                } else {
                    NanoStatusLine(nano, downloaded, onDownload = { askDownload = true })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Or download ${GemmaModel.NAME}, Google's open model (${"%.1f".format(GemmaModel.SIZE / 1_073_741_824.0)} GB), which runs on any phone.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { getGemma = true }) { Text("Get Gemma") }
                    }
                }
                if (working) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            val downloading = downloaded?.done == false
            TextButton(enabled = docs.isNotBlank() && !working && !downloading, onClick = {
                // Not downloaded yet: ask first, rather than quietly going without it.
                if (!gemmaReady && nano?.status == AutoSetup.Nano.DOWNLOADABLE) askDownload = true else start()
            }) { Text(if (working) "Setting up…" else "Set up") }
        },
        dismissButton = { TextButton(enabled = !working, onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Gemma's download progress, or that it's ready. */
@Composable
private fun GemmaStatusLine(ready: Boolean, p: GemmaModel.Progress?, onRetry: () -> Unit, onRemove: () -> Unit) {
    val small = MaterialTheme.typography.bodySmall
    when {
        ready -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("On-device AI ready: ${GemmaModel.NAME}, on the GPU (or CPU).", style = small, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            TextButton(onClick = onRemove) { Text("Remove") }
        }
        p?.running == true -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                if (p.checking) "Checking the download…" else "Downloading ${GemmaModel.NAME}… ${p.bytes / 1_048_576} of ${GemmaModel.SIZE / 1_048_576} MB. It keeps going if you leave this screen.",
                style = small, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.LinearProgressIndicator(progress = { p.bytes.toFloat() / GemmaModel.SIZE }, modifier = Modifier.weight(1f))
                if (!p.checking) TextButton(onClick = { GemmaModel.stop() }) { Text("Stop") }
            }
        }
        p?.error != null -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (p.error.startsWith("Stopped")) "Gemma download: ${p.error}" else "Gemma download failed: ${p.error}", style = small, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
            TextButton(onClick = onRetry) { Text(if (p.bytes > 0) "Resume" else "Try again") }
        }
    }
}

/** Ask before downloading Gemma: it's big. */
@Composable
private fun GetGemmaDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.AutoAwesome, null) },
        title = { Text("Download ${GemmaModel.NAME}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "${GemmaModel.NAME} is Google's open model. It runs entirely on your phone, on the GPU (or the CPU), so nothing you paste leaves the phone.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "It's a ${"%.1f".format(GemmaModel.SIZE / 1_073_741_824.0)} GB download, so Wi-Fi is best, and it needs a phone with about 4 GB of free memory to run. It keeps downloading if you leave this screen, and you can remove it any time.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = { openUrl(context, GemmaModel.PAGE_URL) }) { Text("About the model (Apache 2.0)") }
            }
        },
        confirmButton = {
            TextButton(onClick = { GemmaModel.download(context, Graph.api); onDismiss() }) { Text("Download") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** What the on-device AI can do on this phone, and its download. */
@Composable
private fun NanoStatusLine(nano: AutoSetup.NanoState?, downloaded: AutoSetup.DownloadProgress?, onDownload: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    when {
        nano == null -> Text("Checking for on-device AI…", style = small, color = muted)
        downloaded != null && !downloaded.done -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Downloading Gemini Nano… ${downloaded.bytes / 1_048_576} MB", style = small, color = muted)
            androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        downloaded?.error != null -> Text("Gemini Nano download failed: ${downloaded.error}", style = small, color = MaterialTheme.colorScheme.error)
        nano.status == AutoSetup.Nano.AVAILABLE -> Text("On-device AI ready (Gemini Nano).", style = small, color = MaterialTheme.colorScheme.primary)
        nano.status == AutoSetup.Nano.DOWNLOADING -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Android is downloading Gemini Nano.", style = small, color = muted, modifier = Modifier.weight(1f))
            TextButton(onClick = onDownload) { Text("Show progress") }
        }
        nano.status == AutoSetup.Nano.DOWNLOADABLE -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Gemini Nano can run on this phone but isn't downloaded yet.", style = small, color = muted, modifier = Modifier.weight(1f))
            TextButton(onClick = onDownload) { Text("Download") }
        }
        else -> Text(
            "Google only lets apps use Gemini Nano on some newer phones (such as the Galaxy S25 and later), and this isn't one of them" +
                (nano.reason?.let { " ($it)" } ?: "") + ". Setup still works: settings come from the docs' layout and are checked against the site.",
            style = small, color = muted,
        )
    }
}

/** Every knob of a Custom site: URL templates, where things are in the JSON, and a few starting points. */
@Composable
private fun CustomApiEditor(c: CustomApi, onChange: (CustomApi) -> Unit) {
    Text("Custom API", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
    Text(
        "Placeholders: {base} API URL, {web} website, {tags} search, {page}, {limit}, {offset}, {user}, {key}, {term}, {id}. " +
            "Field paths are dot separated and can index lists, like file.url or media.0.src. Leave a field empty if the site doesn't have it.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text("Start from", style = MaterialTheme.typography.labelLarge)
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CustomApi.templates.forEach { (label, t) ->
            OutlinedButton(onClick = { onChange(t.copy(basicAuth = c.basicAuth)) }, shapes = ButtonDefaults.shapes()) { Text(label) }
        }
    }
    @Composable
    fun field(label: String, value: String, hint: String? = null, set: (String) -> Unit) = OutlinedTextField(
        value, set, label = { Text(label) }, singleLine = true,
        supportingText = hint?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    Text("Searching", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
    field("Posts URL", c.postsUrl, "e.g. {base}/posts.json?tags={tags}&page={page}&limit={limit}") { onChange(c.copy(postsUrl = it)) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            c.tagSeparator.replace(" ", "␣"), { onChange(c.copy(tagSeparator = it.replace("␣", " ").ifEmpty { " " })) },
            label = { Text("Tag separator") }, singleLine = true, modifier = Modifier.weight(1f),
            supportingText = { Text("␣ is a space") },
        )
        OutlinedTextField(
            c.firstPage.toString(), { v -> v.toIntOrNull()?.let { onChange(c.copy(firstPage = it)) } },
            label = { Text("First page") }, singleLine = true, modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            supportingText = { Text("0 or 1") },
        )
    }
    field("Post list path", c.postsPath, "Empty if the response is the list itself") { onChange(c.copy(postsPath = it)) }
    Text("Post fields", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
    field("ID", c.idField) { onChange(c.copy(idField = it)) }
    field("Full file URL", c.fileField) { onChange(c.copy(fileField = it)) }
    field("Sample URL", c.sampleField) { onChange(c.copy(sampleField = it)) }
    field("Thumbnail URL", c.previewField) { onChange(c.copy(previewField = it)) }
    field("Tags", c.tagsField, "A space separated string, a list, or lists by category") { onChange(c.copy(tagsField = it)) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(c.widthField, { onChange(c.copy(widthField = it)) }, label = { Text("Width") }, singleLine = true, modifier = Modifier.weight(1f))
        OutlinedTextField(c.heightField, { onChange(c.copy(heightField = it)) }, label = { Text("Height") }, singleLine = true, modifier = Modifier.weight(1f))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(c.ratingField, { onChange(c.copy(ratingField = it)) }, label = { Text("Rating") }, singleLine = true, modifier = Modifier.weight(1f))
        OutlinedTextField(c.scoreField, { onChange(c.copy(scoreField = it)) }, label = { Text("Score") }, singleLine = true, modifier = Modifier.weight(1f))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(c.md5Field, { onChange(c.copy(md5Field = it)) }, label = { Text("MD5") }, singleLine = true, modifier = Modifier.weight(1f))
        OutlinedTextField(c.extField, { onChange(c.copy(extField = it)) }, label = { Text("Extension") }, singleLine = true, modifier = Modifier.weight(1f))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(c.sourceField, { onChange(c.copy(sourceField = it)) }, label = { Text("Source") }, singleLine = true, modifier = Modifier.weight(1f))
        OutlinedTextField(c.createdField, { onChange(c.copy(createdField = it)) }, label = { Text("Created") }, singleLine = true, modifier = Modifier.weight(1f))
    }
    Text("Tag suggestions (optional)", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
    field("Autocomplete URL", c.autocompleteUrl, "Uses {term}; leave empty to turn suggestions off") { onChange(c.copy(autocompleteUrl = it)) }
    field("Suggestion list path", c.autocompletePath, "Empty if the response is the list itself") { onChange(c.copy(autocompletePath = it)) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(c.autocompleteNameField, { onChange(c.copy(autocompleteNameField = it)) }, label = { Text("Name field") }, singleLine = true, modifier = Modifier.weight(1f))
        OutlinedTextField(c.autocompleteCountField, { onChange(c.copy(autocompleteCountField = it)) }, label = { Text("Count field") }, singleLine = true, modifier = Modifier.weight(1f))
    }
    Text("Links and sign-in", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
    field("Post page URL", c.postPage, "For “open in browser”, e.g. {web}/posts/{id}") { onChange(c.copy(postPage = it)) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text("Send account as HTTP Basic auth", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = c.basicAuth, onCheckedChange = { onChange(c.copy(basicAuth = it)) })
    }
}

/**
 * The site list with an on/off switch per site and drag-to-reorder by the handle. The order is kept
 * locally while dragging and saved when the finger lifts.
 */
@Composable
private fun ReorderableSites(sources: List<Source>, activeId: String, onOpen: (String) -> Unit) {
    val haptics = LocalHaptics.current
    var dragging by remember { mutableStateOf<String?>(null) }
    var order by remember { mutableStateOf(sources) }
    if (dragging == null && order != sources) order = sources
    var offset by remember { mutableFloatStateOf(0f) }
    val heights = remember { mutableStateMapOf<String, Int>() }
    val gap = with(LocalDensity.current) { 2.dp.toPx() }

    fun finish() {
        val id = dragging ?: return
        Graph.sources.moveTo(id, order.indexOfFirst { it.id == id })
        dragging = null
        offset = 0f
    }

    order.forEachIndexed { i, s ->
        key(s.id) {
            val dragged = dragging == s.id
            val auth = when {
                !s.enabled -> " · off"
                s.hasAuth -> " · signed in"
                s.needsAuth -> " · needs API key"
                else -> ""
            }
            Box(
                Modifier
                    .onSizeChanged { heights[s.id] = it.height }
                    .zIndex(if (dragged) 1f else 0f)
                    .graphicsLayer {
                        translationY = if (dragged) offset else 0f
                        if (dragged) { scaleX = 1.02f; scaleY = 1.02f; shadowElevation = 12f }
                        alpha = if (s.enabled || dragged) 1f else 0.6f
                    }
                    .semantics {
                        customActions = listOfNotNull(
                            if (i > 0) CustomAccessibilityAction("Move up") { Graph.sources.moveTo(s.id, i - 1); true } else null,
                            if (i < order.lastIndex) CustomAccessibilityAction("Move down") { Graph.sources.moveTo(s.id, i + 1); true } else null,
                        )
                    },
            ) {
                SettingsAction(
                    title = s.name + if (s.id == activeId) "  ·  browsing" else "",
                    subtitle = "${s.host} · ${s.type.label}$auth",
                    icon = null, shape = MaterialShapes.Circle, index = i, count = order.size,
                    lead = { SourceAvatar(s, 40.dp) },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(
                                checked = s.enabled,
                                onCheckedChange = { haptics.tick(); Graph.sources.setEnabled(s.id, it) },
                            )
                            Icon(
                                Icons.Rounded.DragHandle, "Drag to reorder",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(start = 8.dp)
                                    .size(28.dp)
                                    .pointerInput(s.id) {
                                        detectDragGestures(
                                            onDragStart = { dragging = s.id; offset = 0f; haptics.tick() },
                                            onDragEnd = { finish() },
                                            onDragCancel = { finish() },
                                        ) { change, amount ->
                                            change.consume()
                                            offset += amount.y
                                            val at = order.indexOfFirst { it.id == s.id }
                                            // Swap with a neighbour once dragged past half of it.
                                            if (offset > 0 && at < order.lastIndex) {
                                                val h = (heights[order[at + 1].id] ?: 0) + gap
                                                if (offset > h / 2) {
                                                    order = order.toMutableList().apply { add(at + 1, removeAt(at)) }
                                                    offset -= h; haptics.tick()
                                                }
                                            } else if (offset < 0 && at > 0) {
                                                val h = (heights[order[at - 1].id] ?: 0) + gap
                                                if (-offset > h / 2) {
                                                    order = order.toMutableList().apply { add(at - 1, removeAt(at)) }
                                                    offset += h; haptics.tick()
                                                }
                                            }
                                        }
                                    },
                            )
                        }
                    },
                    onClick = { onOpen(s.id) },
                )
            }
        }
    }
}

@Composable
fun SourceEditScreen(nav: NavHostController, id: String) {
    val existing = remember(id) { Graph.sources.get(id) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isPreset = existing != null && Presets.all.any { it.id == existing.id }

    var name by remember { mutableStateOf(existing?.name ?: "") }
    var type by remember { mutableStateOf(existing?.type ?: ApiType.GELBOORU) }
    var apiUrl by remember { mutableStateOf(existing?.apiUrl ?: "https://") }
    var webUrl by remember { mutableStateOf(existing?.webUrl ?: "") }
    var user by remember { mutableStateOf(existing?.user ?: "") }
    var key by remember { mutableStateOf(existing?.apiKey ?: "") }
    var custom by remember { mutableStateOf(existing?.custom ?: CustomApi()) }
    var docsDialog by remember { mutableStateOf(false) }
    var setupNote by remember { mutableStateOf<AutoSetup.Result?>(null) }
    var showKey by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testPage by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    fun build(): Source? {
        val api = apiUrl.trim().trimEnd('/')
        if (name.isBlank() || !api.startsWith("http")) return null
        return Source(
            id = existing?.id ?: (name.lowercase().replace(Regex("[^a-z0-9]+"), "") + "-" + System.currentTimeMillis().toString(36)),
            name = name.trim(), type = type, apiUrl = api, webUrl = webUrl.trim().trimEnd('/'),
            user = user.trim(), apiKey = key.trim(), needsAuth = existing?.needsAuth ?: false,
            enabled = existing?.enabled ?: true,
            custom = if (type == ApiType.CUSTOM) custom else null,
        )
    }

    fun runTest() {
        val s = normalize(build() ?: return)
        testing = true; testResult = null; testPage = null
        scope.launch {
            val result = runCatching { Graph.api.posts(s, "", limit = 5) }
            testPage = (result.exceptionOrNull() as? WebPageException)?.url
            testResult = result.fold(
                { posts ->
                    if (posts.isEmpty() && s.type == ApiType.CUSTOM) "Failed: the site answered, but no posts were found. Check the post list path and the ID and file fields."
                    else "Works: got ${posts.size} posts."
                },
                { "Failed: ${friendlyError(it)}" },
            )
            testing = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (existing == null) "Add site" else existing.name) },
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                actions = {
                    if (existing != null) IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Rounded.Delete, "Delete") }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!isPreset) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("API type", style = MaterialTheme.typography.labelLarge)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ApiType.entries.forEach { t -> FilterChip(selected = type == t, onClick = { type = t }, label = { Text(t.label) }) }
                }
                OutlinedTextField(
                    apiUrl, { apiUrl = it }, label = { Text("API base URL") }, singleLine = true,
                    supportingText = { Text("e.g. https://safebooru.org") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    webUrl, { webUrl = it }, label = { Text("Website URL (optional)") }, singleLine = true,
                    supportingText = { Text("Only if the website differs from the API host") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text("${existing!!.host} · ${existing.type.label}", style = MaterialTheme.typography.bodyLarge)
            }

            Text("Account", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
            Text(
                when (type) {
                    ApiType.GELBOORU -> "Gelbooru-based sites (Rule34, Gelbooru) want your numeric user ID and API key from Account → Options. Rule34 and Gelbooru won't answer without them."
                    ApiType.DANBOORU -> "Optional. Your username and an API key from your profile. Lifts the 2-tag search limit if your account allows."
                    ApiType.E621 -> "Optional. Your username and API key (Account → Manage API Access). Needed for some posts that are hidden when logged out."
                    ApiType.MOEBOORU -> "Optional. Your username and password hash."
                    ApiType.NOZOMI -> "Nozomi has no accounts; nothing to fill in."
                    ApiType.PHILOMENA -> "Optional. Only the API key is used (Account → Settings); your own filters then apply instead of the site's default one."
                    ApiType.SHIMMIE -> "Shimmie sites don't need an account to browse; nothing to fill in."
                    ApiType.CUSTOM -> "Optional. Used wherever your URL templates say {user} and {key}, or sent as HTTP Basic auth if you switch that on below."
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val helpUrl = (build() ?: existing)?.keyHelpUrl
            if (helpUrl != null) {
                OutlinedButton(onClick = { openUrl(context, helpUrl) }, shapes = ButtonDefaults.shapes()) {
                    Icon(Icons.Rounded.Key, null); Spacer(Modifier.width(8.dp)); Text("Get my API key")
                }
            }
            OutlinedTextField(
                user, { user = it }, label = { Text(type.userLabel) }, singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false), modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                key, { key = it }, label = { Text(type.keyLabel) }, singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) { Icon(if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "Show key") }
                },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            if (type == ApiType.CUSTOM) {
                Button(onClick = { docsDialog = true }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Icon(Icons.Rounded.AutoAwesome, null); Spacer(Modifier.width(8.dp)); Text("Set up from documentation")
                }
                setupNote?.let { res ->
                    Text(
                        res.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if ((res.posts ?: 0) > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                    res.betterType?.let { better ->
                        OutlinedButton(onClick = { type = better; setupNote = null }, shapes = ButtonDefaults.shapes()) { Text("Use the built-in ${better.label} type") }
                    }
                }
                CustomApiEditor(custom) { custom = it }
            }
            if (type == ApiType.GELBOORU) {
                Text(
                    "Tip: on the options page you can copy the whole “&api_key=…&user_id=…” line and paste it into the API key field.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                OutlinedButton(
                    enabled = !testing && build() != null,
                    onClick = { runTest() },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(if (testing) "Testing…" else "Test") }
                Button(
                    enabled = build() != null,
                    onClick = {
                        val s = normalize(build() ?: return@Button)
                        Graph.sources.upsert(s)
                        FeedRegistry.invalidate(s.id)
                        nav.popBackStack()
                    },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.weight(1f),
                ) { Text("Save") }
            }
            testResult?.let {
                Text(it, color = if (it.startsWith("Works")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
            testPage?.let { SeePageButton(it, onDone = { runTest() }) }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (docsDialog) {
        PasteDocsDialog(
            apiUrl = apiUrl,
            onDismiss = { docsDialog = false },
            onDone = { res ->
                custom = res.config
                apiUrl = res.apiUrl
                if (name.isBlank()) name = runCatching { java.net.URI(res.apiUrl).host.removePrefix("www.").removePrefix("api.") }.getOrDefault("")
                setupNote = res
                docsDialog = false
            },
        )
    }

    if (confirmDelete && existing != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Remove ${existing.name}?") },
            text = { Text(if (isPreset) "You can bring it back with “Restore built-in sites”." else "Favorites from this site stay, but you can't open them in the browser anymore.") },
            confirmButton = {
                TextButton(onClick = {
                    Graph.sources.remove(existing.id)
                    FeedRegistry.invalidate(existing.id)
                    confirmDelete = false
                    nav.popBackStack()
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/** Accept the "&api_key=…&user_id=…" string Gelbooru-style sites hand out, pasted into either field. */
private fun normalize(s: Source): Source {
    val blob = s.apiKey + "&" + s.user
    if (!blob.contains("api_key=")) return s
    val key = Regex("api_key=([^&\\s]+)").find(blob)?.groupValues?.get(1) ?: s.apiKey
    val user = Regex("user_id=([^&\\s]+)").find(blob)?.groupValues?.get(1) ?: s.user
    return s.copy(apiKey = key, user = user)
}
